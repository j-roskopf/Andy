package app.andy.ui.actions

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import app.andy.ui.components.dangerOutlinedButtonColors
import app.andy.ui.components.AndyCheckbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.andy.ui.components.Lucide
import app.andy.ui.components.LucideIcon
import app.andy.ui.components.TabBarItem
import app.andy.ui.components.TabBarRow
import app.andy.ui.components.AndyAlertDialog
import app.andy.ui.components.ConfirmationDialog
import app.andy.ui.components.PaneDivider
import app.andy.ui.components.PendingConfirmation
import app.andy.ui.automations.AutomationsScreen
import app.andy.ui.artifacts.ProjectArtifactsScreen
import app.andy.model.ActionProject
import app.andy.model.ActionsConfig
import app.andy.model.AgentLaneKind
import app.andy.model.AgentStatus
import app.andy.model.AgentTask
import app.andy.model.ConfigSource
import app.andy.model.ProjectAction
import app.andy.model.ProjectNote
import app.andy.model.ProjectTask
import app.andy.model.ProjectTaskKind
import app.andy.model.ProjectWorkflowState
import app.andy.model.WorktreeDeleteOutcome
import app.andy.model.WorktreeMergeOutcome
import app.andy.model.WorktreeNode
import app.andy.model.WorkspaceState
import app.andy.domain.isPriorityChat
import app.andy.domain.visibleChatSessions
import app.andy.pickDirectory
import app.andy.rememberCopyText
import app.andy.service.AndyServices
import app.andy.service.RemoteSessionStatus
import app.andy.ui.components.Button
import app.andy.ui.components.CommandPalette
import app.andy.ui.components.CommandPaletteItem
import app.andy.ui.components.EmptyState
import app.andy.ui.components.FilterPill
import app.andy.ui.components.LabeledField
import app.andy.ui.components.OutlinedButton
import app.andy.ui.components.TextField
import app.andy.ui.components.Toolbar
import app.andy.ui.components.Tooltip
import app.andy.ui.components.WorkspaceCanvas
import app.andy.ui.components.WorkspaceEmptyCanvas
import app.andy.ui.components.WorkspaceRail
import app.andy.ui.components.fieldColors
import app.andy.ui.components.primaryButtonColors
import app.andy.ui.agents.AgentPillIcon
import app.andy.ui.agents.AgentTaskComposerPane
import app.andy.ui.agents.AgentTaskDetail
import app.andy.ui.agents.ChatTimelinePane
import app.andy.ui.agents.ChatInboxSectionLabel
import app.andy.ui.agents.ChatSessionSidebarRow
import app.andy.ui.agents.ChatFollowUpDraftMemory
import app.andy.ui.agents.ProjectActivityIndicator
import app.andy.ui.agents.TranscriptScrollMemory
import app.andy.ui.agents.UnreadDot
import app.andy.ui.agents.isChatLaunching
import app.andy.ui.agents.isChatRelaunching
import app.andy.ui.agents.isSessionWorking
import app.andy.ui.components.StatusTag
import app.andy.ui.components.RetainedDestination
import app.andy.ui.components.SuppressHeavyweightSurfacesWhileOpen
import app.andy.ui.theme.AndyColors
import app.andy.ui.theme.AndyLayout
import app.andy.ui.theme.AndySpace
import app.andy.ui.theme.AndyRadius
import app.andy.ui.theme.AndyShape
import app.andy.ui.theme.AndyStroke
import app.andy.ui.theme.PaneDividerTint
import app.andy.ui.theme.Cyan
import app.andy.ui.theme.DisplayFont
import app.andy.ui.theme.MonoFont
import app.andy.ui.theme.Panel
import app.andy.ui.theme.PanelSoft
import app.andy.ui.theme.Red
import app.andy.ui.theme.Rust
import app.andy.ui.theme.TextPrimary
import app.andy.ui.theme.TextSecondary
import app.andy.ui.theme.andyTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.painterResource

private data class EditingProject(val project: ActionProject?)
private data class EditingAction(val projectId: String, val action: ProjectAction?)
private data class ProjectChatLists(val active: List<AgentTask>, val archived: List<AgentTask>)
private data class SpecEditorSeed(val title: String, val brief: String)

private val ProjectChatSort =
    compareByDescending<AgentTask> { it.createdAtMillis }

/** Spec/Build/Review agent turns that should light project + Tasks-tab activity chrome. */
private fun isWorkflowAgentBusy(task: AgentTask): Boolean =
    task.workflowTaskId != null &&
        (isSessionWorking(task) || isChatLaunching(task) || isChatRelaunching(task))

private enum class ProjectCanvas(val label: String) {
    Chat("Chat"),
    Timeline("Timeline"),
    Tasks("Tasks"),
    Artifacts("Artifacts"),
    Automations("Automations"),
    Kanban("Kanban"),
    Runbook("Runbook"),
    Scratchpad("Scratchpad"),
    Worktrees("Worktrees"),
}

private const val RecentSessionsPerProject = 5
private const val ShowMoreSessionsIncrement = 20
private val ProjectNavigatorWidth = 208.dp
private val ProjectNavigatorTopStrip = 44.dp

/**
 * How long the outgoing project list is held after a host switch reports success. Only a release
 * valve — the destination config normally arrives in well under a second and ends the switch.
 */
private const val HostSwitchReleaseMillis = 8_000L
/** Slow enough not to flash on a warm host that reconnects instantly. */
private const val HostSwitchFadeInMillis = 220
private const val HostSwitchFadeOutMillis = 160

@Composable
private fun ProjectCockpit(
    services: AndyServices,
    incomingConfig: ActionsConfig,
    onConfigChange: (ActionsConfig) -> Unit,
    agentTasks: List<AgentTask>,
    preferredProjectId: String?,
    onPreferredProjectChange: (String) -> Unit,
    workspaceReady: Boolean,
    initialWorkflowTaskId: String?,
    initialCanvasLabel: String?,
    requestedAgentTaskId: String?,
    requestedProjectId: String?,
    onRequestedAgentTaskConsumed: () -> Unit,
    onNotifyTerminalRun: (String) -> Unit,
    active: Boolean,
    workspaceState: WorkspaceState,
    onUpdateWorkspace: ((WorkspaceState) -> WorkspaceState) -> Unit,
    onViewedTaskChange: (String?) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val agentCliStatuses by services.agentRuns.cliStatuses.collectAsState()
    val outdatedCliUpdates by services.cliUpdates.outdated.collectAsState()
    val updatingCliKinds by services.cliUpdates.updating.collectAsState()
    val workflowProjects by services.projectWorkflows.projects.collectAsState()
    val remoteSession by services.remoteSession.state.collectAsState()
    val savedTargetProjects by services.remoteSession.savedTargetProjects.collectAsState()
    val mergeRemoteProjects = workspaceState.mergeRemoteProjects
    var selectedProjectId by remember { mutableStateOf<String?>(null) }
    var selectedTaskId by remember { mutableStateOf<String?>(null) }
    var selectedWorkflowTaskId by remember { mutableStateOf<String?>(null) }
    var initialWorkflowSelectionApplied by remember { mutableStateOf(false) }
    var canvas by remember {
        mutableStateOf(
            ProjectCanvas.entries.firstOrNull { it.label.equals(initialCanvasLabel, ignoreCase = true) }
                ?: ProjectCanvas.Chat,
        )
    }
    LaunchedEffect(canvas, selectedProjectId) {
        val projectId = selectedProjectId ?: return@LaunchedEffect
        services.plugins.emitEvent(
            event = "tab.focused",
            data = mapOf(
                "tab_id" to canvas.name.lowercase(),
                "tab_label" to canvas.label,
                "workspace_id" to projectId,
            ),
            context = app.andy.model.PluginInvocationContext(
                workspaceId = projectId,
                tabId = canvas.name.lowercase(),
                tabLabel = canvas.label,
            ),
        )
    }
    var selectedArtifactId by remember { mutableStateOf<String?>(null) }
    var commandPaletteOpen by remember { mutableStateOf(false) }
    var editingProject by remember { mutableStateOf<EditingProject?>(null) }
    var editingAction by remember { mutableStateOf<EditingAction?>(null) }
    var specEditorOpen by remember { mutableStateOf(false) }
    var specEditorSeed by remember { mutableStateOf<SpecEditorSeed?>(null) }
    var editingSpec by remember { mutableStateOf<ProjectTask?>(null) }
    var buildEditor by remember { mutableStateOf<BuildEditorSeed?>(null) }
    var profilesOpen by remember { mutableStateOf(false) }
    var pendingConfirmation by remember { mutableStateOf<PendingConfirmation?>(null) }
    /** Host being switched to on behalf of a merged "other host" project row. */
    var switchingToHost by remember { mutableStateOf<ProjectHost?>(null) }
    /** Project to select once the newly attached host's actions.toml arrives. */
    var pendingRemoteProjectId by remember { mutableStateOf<String?>(null) }
    var switchingHostLabel by remember { mutableStateOf("") }
    /**
     * A host switch tears the old backend down before the new config arrives, so for a moment
     * `incomingConfig` is the *local* list. Rendering that would flash a third project list —
     * and steal the selection — between the one the user left and the one they asked for, so the
     * outgoing list is held on screen until the destination is ready.
     */
    // Also covers a switch started from the Local/Remote sidebar switcher, which flashes the same
    // way — the backend swap is identical, only the entry point differs.
    val switchingHosts = switchingToHost != null ||
        pendingRemoteProjectId != null ||
        remoteSession.status == RemoteSessionStatus.Connecting
    var heldConfig by remember { mutableStateOf(incomingConfig) }
    LaunchedEffect(incomingConfig, switchingHosts) {
        if (!switchingHosts) {
            heldConfig = incomingConfig
            // Stale label would mislabel the next sidebar-initiated switch.
            switchingHostLabel = ""
        }
    }
    val config = if (switchingHosts) heldConfig else incomingConfig
    val transcriptScrollMemory = remember { TranscriptScrollMemory() }
    val followUpDraftMemory = remember { ChatFollowUpDraftMemory() }
    var expandedActionId by remember { mutableStateOf<String?>(null) }
    val projectSessionVisibleLimits = remember { mutableStateMapOf<String, Int>() }
    var viewingArchivedForProjectId by remember { mutableStateOf<String?>(null) }
    val expandedProjectIds = workspaceState.expandedProjectChatIds
    fun updateExpandedProjectIds(transform: (Set<String>) -> Set<String>) {
        onUpdateWorkspace { it.copy(expandedProjectChatIds = transform(it.expandedProjectChatIds)) }
    }
    val project = config.projects.firstOrNull { it.id == selectedProjectId }
    val loadedProjectWorkflow = project?.let { workflowProjects[it.id] }
    val effectiveProjectWorkflow = project?.let { loadedProjectWorkflow ?: ProjectWorkflowState(it.id) }

    fun selectProject(projectId: String, rememberAsPreferred: Boolean = true) {
        selectedProjectId = projectId
        if (rememberAsPreferred) onPreferredProjectChange(projectId)
    }

    /**
     * Opens a project that lives on another host: attach Andy there first (connecting to a
     * previously used host is usually instant — it stays warm), then select the project once its
     * config lands.
     */
    fun openOtherHostProject(row: OtherHostProjectRow) {
        if (switchingHosts) return
        scope.launch {
            switchingHostLabel = row.hostLabel
            switchingToHost = row.host
            val result = when (val host = row.host) {
                ProjectHost.Local -> {
                    services.remoteSession.disconnect()
                    Result.success(Unit)
                }
                is ProjectHost.Ssh -> services.remoteSession.connect(host.target)
            }
            switchingToHost = null
            if (result.isSuccess) {
                pendingRemoteProjectId = row.project.id
            } else {
                pendingConfirmation = PendingConfirmation(
                    title = "Could not connect to ${row.hostLabel}",
                    message = result.exceptionOrNull()?.message
                        ?: "SSH connect failed. Check the host from the Local/Remote switcher.",
                    confirmLabel = "OK",
                ) {}
            }
        }
    }

    fun ensureWorkflowProjectLoaded() {
        project?.id?.let { projectId -> scope.launch { services.projectWorkflows.ensureProject(projectId) } }
    }

    fun requestDeleteChat(task: AgentTask, force: Boolean = false) {
        if (force) {
            scope.launch {
                transcriptScrollMemory.remove(task.id)
                followUpDraftMemory.remove(task.id)
                services.agentRuns.delete(task.id, task.ownsWorktree, force = true)
                if (selectedTaskId == task.id) selectedTaskId = null
            }
            return
        }
        pendingConfirmation = PendingConfirmation(
            title = "Delete chat?",
            message = "Permanently removes \"${task.title}\" and its saved transcript.",
            confirmLabel = "Delete",
        ) {
            scope.launch {
                when (
                    val outcome = services.agentRuns.delete(task.id, task.ownsWorktree)
                ) {
                    WorktreeDeleteOutcome.Deleted -> {
                        transcriptScrollMemory.remove(task.id)
                        followUpDraftMemory.remove(task.id)
                        if (selectedTaskId == task.id) selectedTaskId = null
                    }
                    is WorktreeDeleteOutcome.BlockedByChildren -> {
                        val childList = outcome.children.joinToString("\n") { child ->
                            "• ${child.title} (${child.branch})"
                        }
                        pendingConfirmation = PendingConfirmation(
                            title = "Delete worktree with children?",
                            message = "\"${task.title}\" still has nested worktrees:\n$childList\n\nDelete anyway? Child worktrees become roots and keep their branches.",
                            confirmLabel = "Delete anyway",
                        ) { requestDeleteChat(task, force = true) }
                    }
                }
            }
        }
    }

    LaunchedEffect(workspaceReady, config.projects, preferredProjectId) {
        if (!workspaceReady) return@LaunchedEffect
        // A host switch has its own destination in mind; letting this fall back to the preferred
        // project first would render one frame of the wrong project before that lands.
        if (pendingRemoteProjectId != null) return@LaunchedEffect
        val projectIds = config.projects.map { it.id }
        if (selectedProjectId !in projectIds) {
            selectedProjectId = preferredProjectId?.takeIf { it in projectIds }
                ?: config.projects.firstOrNull()?.id
        }
    }
    // Watches the incoming config, not the held one: this is what ends the switch. Runs after the
    // selection effect above so a just-attached host lands on the project the user actually
    // clicked, not on the preferred/first one that effect would restore.
    LaunchedEffect(incomingConfig.projects, pendingRemoteProjectId) {
        val pending = pendingRemoteProjectId ?: return@LaunchedEffect
        if (incomingConfig.projects.none { it.id == pending }) return@LaunchedEffect
        selectProject(pending)
        selectedTaskId = null
        selectedWorkflowTaskId = null
        canvas = ProjectCanvas.Chat
        pendingRemoteProjectId = null
    }
    // Safety valve: if the destination never lists that project (its actions.toml changed, or the
    // config never lands), release the held list rather than leaving the UI frozen mid-switch.
    LaunchedEffect(pendingRemoteProjectId) {
        if (pendingRemoteProjectId == null) return@LaunchedEffect
        delay(HostSwitchReleaseMillis)
        pendingRemoteProjectId = null
    }
    LaunchedEffect(active, mergeRemoteProjects) {
        if (active && mergeRemoteProjects) services.remoteSession.refreshSavedTargetProjects()
    }
    LaunchedEffect(requestedAgentTaskId, requestedProjectId, agentTasks) {
        val taskId = requestedAgentTaskId ?: return@LaunchedEffect
        val task = agentTasks.firstOrNull { it.id == taskId && it.projectId == requestedProjectId }
        if (task != null) {
            task.projectId?.let { selectProject(it) }
            selectedTaskId = task.id
            if (task.archived) viewingArchivedForProjectId = task.projectId
            canvas = ProjectCanvas.Chat
            services.agentRuns.setChatViewing(task.id, viewing = true)
        }
        onRequestedAgentTaskConsumed()
    }
    LaunchedEffect(selectedProjectId) {
        val projectId = selectedProjectId
        if (projectId != null) {
            services.projectWorkflows.ensureProject(projectId)
            if (initialWorkflowSelectionApplied || initialWorkflowTaskId == null) {
                selectedWorkflowTaskId = null
            }
        }
    }
    LaunchedEffect(selectedProjectId, loadedProjectWorkflow?.tasks, initialWorkflowTaskId) {
        val initialTaskId = initialWorkflowTaskId ?: return@LaunchedEffect
        if (!initialWorkflowSelectionApplied && loadedProjectWorkflow?.tasks?.any { it.id == initialTaskId } == true) {
            selectedWorkflowTaskId = initialTaskId
            canvas = ProjectCanvas.Tasks
            initialWorkflowSelectionApplied = true
        }
    }

    // cliStatuses load asynchronously after Actions can already be active; include them so
    // the first non-empty discovery (and later version changes) re-trigger the check.
    val cliUpdateProbeKey = remember(agentCliStatuses) {
        agentCliStatuses
            .asSequence()
            .filter { it.available }
            .map { "${it.kind.name}:${it.version.orEmpty()}" }
            .sorted()
            .joinToString("|")
    }
    LaunchedEffect(active, cliUpdateProbeKey) {
        if (active && cliUpdateProbeKey.isNotEmpty()) {
            services.cliUpdates.checkForUpdates()
        }
    }

    val searchActive = false
    // Project chats and Spec/Build/Review stage completions both light the project row.
    // Workflow runs are not listed under Chat, so their unread also drives the Tasks tab.
    val unreadProjectIds = remember(agentTasks, config.projects) {
        val validProjectIds = config.projects.mapTo(mutableSetOf()) { it.id }
        agentTasks.mapNotNullTo(mutableSetOf()) { task ->
            task.projectId?.takeIf { task.unread && !task.archived && it in validProjectIds }
        }
    }
    val unreadWorkflowProjectIds = remember(agentTasks, config.projects) {
        val validProjectIds = config.projects.mapTo(mutableSetOf()) { it.id }
        agentTasks.mapNotNullTo(mutableSetOf()) { task ->
            task.projectId?.takeIf {
                task.unread && !task.archived && task.workflowTaskId != null && it in validProjectIds
            }
        }
    }
    // Spec/Build/Review runs are not listed as project chats, so surface their
    // activity on the project row and Tasks tab instead.
    val activeWorkflowProjectIds = remember(agentTasks, workflowProjects, config.projects) {
        val validProjectIds = config.projects.mapTo(mutableSetOf()) { it.id }
        buildSet {
            agentTasks.forEach { task ->
                val projectId = task.projectId ?: return@forEach
                if (projectId in validProjectIds && isWorkflowAgentBusy(task)) add(projectId)
            }
            workflowProjects.forEach { (projectId, workflow) ->
                if (projectId in validProjectIds && workflow.tasks.any { it.isInFlight }) {
                    add(projectId)
                }
            }
        }
    }
    val projectChatLists = remember(agentTasks) {
        agentTasks
            .asSequence()
            .filter { it.workflowTaskId == null && it.projectId != null }
            .groupBy { it.projectId!! }
            .mapValues { (_, tasks) ->
                ProjectChatLists(
                    active = tasks.filter { !it.archived }.sortedWith(ProjectChatSort),
                    archived = tasks.filter { it.archived }.sortedByDescending { it.createdAtMillis },
                )
            }
    }
    val sidebarEntries = remember(config.projects) {
        config.projects.map { ProjectSidebarEntry(it) }
    }
    val activeRemoteTarget = remoteSession.target?.takeIf { remoteSession.isRemote }
    // While remoted the main list is the remote host's, so this machine's own projects become
    // "elsewhere" and have to be read separately to stay in the merged view.
    var localProjectsWhileRemote by remember { mutableStateOf<List<ActionProject>>(emptyList()) }
    LaunchedEffect(mergeRemoteProjects, activeRemoteTarget) {
        localProjectsWhileRemote = if (mergeRemoteProjects && activeRemoteTarget != null) {
            runCatching { services.actionConfig.load().projects }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
    }
    val computedRemoteRows = remember(
        mergeRemoteProjects,
        savedTargetProjects,
        activeRemoteTarget,
        remoteSession.targetAliases,
        localProjectsWhileRemote,
    ) {
        otherHostProjectRows(
            enabled = mergeRemoteProjects,
            savedTargetProjects = savedTargetProjects,
            activeTarget = activeRemoteTarget,
            localProjects = localProjectsWhileRemote,
            displayNameFor = remoteSession::displayNameFor,
        )
    }
    val computedUnreachableHosts = remember(mergeRemoteProjects, savedTargetProjects, activeRemoteTarget, remoteSession.targetAliases) {
        unreachableRemoteHosts(
            enabled = mergeRemoteProjects,
            savedTargetProjects = savedTargetProjects,
            activeTarget = activeRemoteTarget,
            displayNameFor = remoteSession::displayNameFor,
        )
    }
    // These follow the live session, which flips to the destination before its project list
    // arrives — held alongside [config] so the sidebar moves once, not twice.
    var heldRemoteRows by remember { mutableStateOf(computedRemoteRows) }
    var heldUnreachableHosts by remember { mutableStateOf(computedUnreachableHosts) }
    LaunchedEffect(computedRemoteRows, computedUnreachableHosts, switchingHosts) {
        if (!switchingHosts) {
            heldRemoteRows = computedRemoteRows
            heldUnreachableHosts = computedUnreachableHosts
        }
    }
    val remoteProjectRows = if (switchingHosts) heldRemoteRows else computedRemoteRows
    val unreachableHosts = if (switchingHosts) heldUnreachableHosts else computedUnreachableHosts
    val commandPaletteItems = remember(config.projects, projectChatLists, remoteProjectRows) {
        buildList {
            config.projects.forEach { project ->
                add(
                    CommandPaletteItem(
                        id = "project:${project.id}",
                        label = project.name,
                        group = "Projects",
                        supporting = project.contextDir.takeIf { it.isNotBlank() },
                        keywords = listOf(project.contextDir) + project.actions.map { it.name },
                    ),
                )
                val chats = projectChatLists[project.id] ?: ProjectChatLists(emptyList(), emptyList())
                (chats.active + chats.archived).distinctBy { it.id }.forEach { task ->
                    add(
                        CommandPaletteItem(
                            id = "chat:${task.id}",
                            label = task.title.ifBlank { "Untitled chat" },
                            group = "Chats",
                            supporting = project.name,
                            keywords = listOfNotNull(
                                task.prompt.takeIf { it.isNotBlank() },
                                task.agent.name,
                            ),
                        ),
                    )
                }
            }
            // Listed after everything local so a same-named project on this host still ranks first.
            remoteProjectRows.forEach { row ->
                add(
                    CommandPaletteItem(
                        id = "remote-project:${row.key}",
                        label = row.project.name,
                        group = "Projects on other hosts",
                        supporting = row.hostLabel,
                        keywords = listOfNotNull(
                            row.project.contextDir,
                            (row.host as? ProjectHost.Ssh)?.target,
                        ),
                    ),
                )
            }
        }
    }
    val projectTasks = project?.let { item ->
        agentTasks
            .filter { it.projectId == item.id && !it.archived }
            .sortedByDescending { it.createdAtMillis }
    }.orEmpty()
    val unreadWorkflowTaskIds = remember(projectTasks) {
        projectTasks.mapNotNullTo(mutableSetOf()) { task ->
            task.workflowTaskId?.takeIf { task.unread }
        }
    }
    val selectedProjectTask = project?.let { item ->
        agentTasks.firstOrNull { it.id == selectedTaskId && it.projectId == item.id }
    }
    // Open chats stay read — including while a live run is on screen.
    // Only while Projects is the active destination: RetainedDestination keeps this
    // screen composed off-page, and clearing unread there would hide the badge.
    DisposableEffect(active, selectedProjectTask?.id, canvas) {
        val taskId = selectedProjectTask?.id?.takeIf {
            active && (canvas == ProjectCanvas.Chat || canvas == ProjectCanvas.Timeline)
        }
        if (taskId != null) {
            services.agentRuns.setChatViewing(taskId, viewing = true)
            onViewedTaskChange(taskId)
        }
        onDispose {
            if (taskId != null) {
                services.agentRuns.setChatViewing(taskId, viewing = false)
                onViewedTaskChange(null)
            }
        }
    }
    val viewingChatId = selectedProjectTask?.id?.takeIf {
        active && (canvas == ProjectCanvas.Chat || canvas == ProjectCanvas.Timeline)
    }
    SideEffect {
        if (viewingChatId != null) onViewedTaskChange(viewingChatId)
    }
    LaunchedEffect(loadedProjectWorkflow?.tasks, selectedWorkflowTaskId) {
        if (selectedWorkflowTaskId != null && loadedProjectWorkflow != null && loadedProjectWorkflow.tasks.none { it.id == selectedWorkflowTaskId }) {
            selectedWorkflowTaskId = null
        }
    }
    // Selecting a workflow task clears stage-completion unread the same way opening a
    // chat clears chat unread. Spec plan viewing also calls markRead; this covers Build /
    // Review / Verification and any leftover Spec attempts.
    val selectedWorkflowUnreadRunIds = remember(
        active,
        canvas,
        selectedWorkflowTaskId,
        loadedProjectWorkflow?.tasks,
        projectTasks,
    ) {
        if (!active || canvas != ProjectCanvas.Tasks) return@remember emptyList()
        val workflowTaskId = selectedWorkflowTaskId ?: return@remember emptyList()
        val workflowTask = loadedProjectWorkflow?.tasks?.firstOrNull { it.id == workflowTaskId }
            ?: return@remember emptyList()
        workflowTask.attempts.mapNotNull { attempt ->
            projectTasks.firstOrNull { it.id == attempt.runId && it.unread }?.id
        }
    }
    LaunchedEffect(selectedWorkflowUnreadRunIds) {
        selectedWorkflowUnreadRunIds.forEach { runId ->
            services.agentRuns.markRead(runId)
        }
    }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                if (event.key != Key.K) return@onPreviewKeyEvent false
                if (!(event.isMetaPressed || event.isCtrlPressed)) return@onPreviewKeyEvent false
                commandPaletteOpen = true
                true
            },
    ) {
        val chatMinWidth = 620.dp
        var projectPaneWidth by remember(workspaceState.projectListPaneWidth) {
            mutableStateOf(workspaceState.projectListPaneWidth)
        }

        Column(Modifier.fillMaxSize()) {
            Row(Modifier.weight(1f).fillMaxWidth()) {
                AnimatedVisibility(
                    visible = workspaceState.projectListPaneVisible,
                    enter = expandHorizontally(animationSpec = tween(220)) + fadeIn(animationSpec = tween(220)),
                    exit = shrinkHorizontally(animationSpec = tween(220)) + fadeOut(animationSpec = tween(160)),
                ) {
                    Row(Modifier.fillMaxHeight()) {
                    WorkspaceRail(
                        Modifier
                            .width(projectPaneWidth.dp)
                            .fillMaxHeight(),
                        contentSpacing = AndySpace.Space2,
                    ) {
                    ProjectsSidebarHeader(
                        onOpenSearch = { commandPaletteOpen = true },
                        onNew = { editingProject = EditingProject(null) },
                    )
                    LazyColumn(modifier = Modifier.weight(1f)) {
                        if (sidebarEntries.isEmpty()) {
                            item {
                                EmptyState("Create a project to start")
                            }
                        }
                        items(sidebarEntries, key = { entry -> entry.project.id }) { entry ->
                            val item = entry.project
                            val chatLists = projectChatLists[item.id] ?: ProjectChatLists(emptyList(), emptyList())
                            val sessions = chatLists.active
                            val archivedSessions = chatLists.archived
                            val viewingArchived = viewingArchivedForProjectId == item.id
                            val sessionsCollapsed = !searchActive && item.id !in expandedProjectIds
                            val pinPriority = workspaceState.agentPinPriorityChats && !viewingArchived
                            val sourceSessions = when {
                                entry.searchSessions != null -> entry.searchSessions
                                sessionsCollapsed -> emptyList()
                                viewingArchived -> archivedSessions
                                else -> sessions
                            }
                            val sessionVisibleLimit = when {
                                entry.searchSessions != null -> Int.MAX_VALUE
                                viewingArchived -> Int.MAX_VALUE
                                else -> projectSessionVisibleLimits[item.id] ?: RecentSessionsPerProject
                            }
                            val visibleSessions = visibleChatSessions(
                                sessions = sourceSessions,
                                pinPriority = pinPriority,
                                limit = sessionVisibleLimit,
                            )
                            ProjectSessionGroup(
                                project = item,
                                selected = item.id == selectedProjectId,
                                hasUnread = item.id in unreadProjectIds,
                                hasActiveWorkflow = item.id in activeWorkflowProjectIds,
                                sessions = visibleSessions,
                                pinPriority = pinPriority && visibleSessions.any { it.isPriorityChat() },
                                selectedSessionId = selectedTaskId,
                                sessionsCollapsed = sessionsCollapsed,
                                viewingArchived = viewingArchived && entry.searchSessions == null,
                                archivedCount = archivedSessions.size,
                                showMore = !searchActive && !sessionsCollapsed && !viewingArchived &&
                                    visibleSessions.size < sessions.size,
                                onToggleProject = {
                                    if (item.id == selectedProjectId) {
                                        updateExpandedProjectIds { ids ->
                                            if (sessionsCollapsed) ids + item.id else ids - item.id
                                        }
                                    } else {
                                        updateExpandedProjectIds { it + item.id }
                                        selectProject(item.id)
                                        selectedWorkflowTaskId = null
                                        canvas = ProjectCanvas.Chat
                                    }
                                },
                                onOpenSession = { task ->
                                    updateExpandedProjectIds { it + item.id }
                                    selectProject(item.id)
                                    selectedTaskId = task.id
                                    canvas = ProjectCanvas.Chat
                                    services.agentRuns.setChatViewing(task.id, viewing = true)
                                },
                                onMarkSessionUnread = { task -> services.agentRuns.markUnread(task.id) },
                                onArchiveSession = { task ->
                                    services.agentRuns.archive(task.id)
                                    if (selectedTaskId == task.id) selectedTaskId = null
                                },
                                onUnarchiveSession = { task -> services.agentRuns.unarchive(task.id) },
                                onDeleteSession = ::requestDeleteChat,
                                onShowMore = {
                                    projectSessionVisibleLimits[item.id] =
                                        sessionVisibleLimit + ShowMoreSessionsIncrement
                                },
                                onToggleArchived = {
                                    viewingArchivedForProjectId = if (viewingArchived) null else item.id
                                    projectSessionVisibleLimits.remove(item.id)
                                },
                                onNewChat = {
                                    updateExpandedProjectIds { it + item.id }
                                    viewingArchivedForProjectId = null
                                    selectProject(item.id)
                                    selectedTaskId = null
                                    selectedWorkflowTaskId = null
                                    canvas = ProjectCanvas.Chat
                                },
                                onEditProject = { editingProject = EditingProject(item) },
                            )
                        }
                        if (remoteProjectRows.isNotEmpty() || unreachableHosts.isNotEmpty()) {
                            item(key = "remote-projects-header") {
                                ChatInboxSectionLabel("On other hosts")
                            }
                        }
                        items(remoteProjectRows, key = { row -> row.key }) { row ->
                            OtherHostProjectSidebarRow(
                                row = row,
                                connecting = switchingToHost == row.host,
                                onClick = { openOtherHostProject(row) },
                            )
                        }
                        items(unreachableHosts, key = { host -> "remote-host:${host.target}" }) { host ->
                            RemoteHostUnavailableRow(
                                hostLabel = remoteSession.displayNameFor(host.target),
                                error = host.error,
                            )
                        }
                    }
                    }
                    PaneDivider(
                        drawLine = false,
                        onDrag = { dragX ->
                            projectPaneWidth = (projectPaneWidth + dragX).coerceIn(0f, 600f)
                        },
                        onDragEnd = {
                            if (projectPaneWidth < 80f) {
                                projectPaneWidth = AndyLayout.ListWidth.value
                                onUpdateWorkspace {
                                    it.copy(projectListPaneVisible = false, projectListPaneWidth = AndyLayout.ListWidth.value)
                                }
                            } else {
                                projectPaneWidth = projectPaneWidth.coerceAtLeast(220f)
                                onUpdateWorkspace {
                                    it.copy(projectListPaneVisible = true, projectListPaneWidth = projectPaneWidth)
                                }
                            }
                        },
                    )
                    }
                }
                val current = project
                if (current == null) {
                    WorkspaceCanvas(Modifier.weight(1f).fillMaxHeight()) {
                        WorkspaceEmptyCanvas("Create a project to start")
                    }
                } else {
                    WorkspaceCanvas(Modifier.widthIn(min = chatMinWidth).weight(1f).fillMaxHeight()) {
                        Box(Modifier.fillMaxSize()) {
                        Box(
                            Modifier
                                .fillMaxSize()
                                // Reserve the top strip for the floating navigator pill.
                                .padding(top = ProjectNavigatorTopStrip)
                                .testTag(
                                    when (canvas) {
                                        ProjectCanvas.Chat -> "project-chat-pane"
                                        ProjectCanvas.Timeline -> "project-timeline-pane-host"
                                        else -> "project-task-dock"
                                    },
                                ),
                        ) {
                            // Keep visited project tabs mounted so composer/follow-up drafts
                            // (and other local pane state) survive Chat ↔ Tasks ↔ … switches.
                            val chatActive = canvas == ProjectCanvas.Chat
                            RetainedDestination(active = chatActive) {
                                val selected = agentTasks.firstOrNull { it.id == selectedTaskId && it.projectId == current.id }
                                Box(Modifier.fillMaxSize()) {
                                    // Keep the composer mounted so draft text/images survive opening a transcript.
                                    RetainedDestination(active = selected == null) {
                                        AgentTaskComposerPane(
                                            services,
                                            agentCliStatuses,
                                            current,
                                            onSubmit = { draft -> scope.launch { selectedTaskId = services.agentRuns.createAndStart(draft).id } },
                                            modifier = Modifier.fillMaxSize(),
                                            workspaceState = workspaceState,
                                            dictationActive = active && chatActive && selected == null,
                                        )
                                    }
                                    if (selected != null) {
                                        AgentTaskDetail(
                                            services,
                                            selected,
                                            onDelete = ::requestDeleteChat,
                                            showHeader = false,
                                            transcriptScrollMemory = transcriptScrollMemory,
                                            followUpDraftMemory = followUpDraftMemory,
                                            workspaceState = workspaceState,
                                            modifier = Modifier.fillMaxSize(),
                                            dictationActive = active && chatActive,
                                            onOpenKanbanCard = {
                                                canvas = ProjectCanvas.Kanban
                                            },
                                        )
                                    }
                                }
                            }
                            RetainedDestination(active = canvas == ProjectCanvas.Timeline) {
                                val selected = agentTasks.firstOrNull { it.id == selectedTaskId && it.projectId == current.id }
                                ChatTimelinePane(
                                    services = services,
                                    task = selected,
                                    workspaceState = workspaceState,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                            RetainedDestination(active = canvas == ProjectCanvas.Tasks) {
                                val workflow = effectiveProjectWorkflow ?: ProjectWorkflowState(current.id)
                                Row(
                                    Modifier.fillMaxSize(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    ProjectWorkflowList(
                                        workflow = workflow,
                                        selectedTaskId = selectedWorkflowTaskId,
                                        unreadWorkflowTaskIds = unreadWorkflowTaskIds,
                                        collapsedTaskIds = workspaceState.collapsedWorkflowTaskIds,
                                        onCollapsedTaskIdsChange = { ids ->
                                            onUpdateWorkspace { it.copy(collapsedWorkflowTaskIds = ids) }
                                        },
                                        onSelectTask = { selectedWorkflowTaskId = it },
                                        onNewSpec = {
                                            ensureWorkflowProjectLoaded()
                                            editingSpec = null
                                            specEditorSeed = null
                                            specEditorOpen = true
                                        },
                                        onNewBuild = {
                                            ensureWorkflowProjectLoaded()
                                            buildEditor = BuildEditorSeed()
                                        },
                                        onProfiles = {
                                            ensureWorkflowProjectLoaded()
                                            profilesOpen = true
                                        },
                                        modifier = Modifier.width(360.dp).fillMaxHeight(),
                                    )
                                    PaneDivider(onDrag = {})
                                    ProjectWorkflowDetail(
                                        services = services,
                                        workflow = workflow,
                                        task = workflow.tasks.firstOrNull { it.id == selectedWorkflowTaskId },
                                        agentTasks = projectTasks,
                                        onNewBuildFromPlan = { buildEditor = BuildEditorSeed(plan = it) },
                                        onOpenRun = { runId ->
                                            selectedTaskId = runId
                                            canvas = ProjectCanvas.Chat
                                            services.agentRuns.setChatViewing(runId, viewing = true)
                                        },
                                        onOpenArtifact = { artifactId ->
                                            selectedArtifactId = artifactId
                                            canvas = ProjectCanvas.Artifacts
                                        },
                                        onEdit = { task ->
                                            ensureWorkflowProjectLoaded()
                                            if (task.kind == ProjectTaskKind.Spec) {
                                                editingSpec = task
                                                specEditorSeed = null
                                                specEditorOpen = true
                                            } else {
                                                buildEditor = BuildEditorSeed(buildTaskId = task.linkedBuildTaskId ?: task.id)
                                            }
                                        },
                                        onDelete = { task ->
                                            val hasChildren = task.kind == ProjectTaskKind.Spec && workflow.tasks.any { it.linkedSpecTaskId == task.id }
                                            pendingConfirmation = PendingConfirmation(
                                                title = "Delete ${task.kind.label}?",
                                                message = if (hasChildren) "This Spec has Build/Review/Verification children. Delete the entire workflow?" else "Deletes this Build workflow and its linked Review/Verification records. Run history and worktrees remain unless removed separately.",
                                                confirmLabel = "Delete",
                                            ) { scope.launch { services.projectWorkflows.deleteTask(task.id, cascade = hasChildren); selectedWorkflowTaskId = null } }
                                        },
                                        modifier = Modifier.weight(1f).fillMaxHeight(),
                                    )
                                }
                            }
                            RetainedDestination(active = canvas == ProjectCanvas.Artifacts) {
                                ProjectArtifactsScreen(
                                    services = services,
                                    projectId = current.id,
                                    projects = config.projects,
                                    initialSelectedId = selectedArtifactId,
                                    onOpenChat = { taskId ->
                                        selectedTaskId = taskId
                                        canvas = ProjectCanvas.Chat
                                        services.agentRuns.setChatViewing(taskId, viewing = true)
                                    },
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                            RetainedDestination(active = canvas == ProjectCanvas.Automations) {
                                AutomationsScreen(
                                    services = services,
                                    project = current,
                                    onOpenChat = { chatTaskId ->
                                        selectedTaskId = chatTaskId
                                        canvas = ProjectCanvas.Chat
                                        services.agentRuns.setChatViewing(chatTaskId, viewing = true)
                                    },
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                            RetainedDestination(active = canvas == ProjectCanvas.Kanban) {
                                KanbanBoardScreen(
                                    services = services,
                                    project = current,
                                    onCreateSpec = { card ->
                                        ensureWorkflowProjectLoaded()
                                        editingSpec = null
                                        specEditorSeed = SpecEditorSeed(
                                            title = card.title,
                                            brief = card.description.ifBlank { card.title },
                                        )
                                        specEditorOpen = true
                                        canvas = ProjectCanvas.Tasks
                                    },
                                    onOpenChat = { chatTaskId ->
                                        selectedTaskId = chatTaskId
                                        canvas = ProjectCanvas.Chat
                                        services.agentRuns.setChatViewing(chatTaskId, viewing = true)
                                    },
                                )
                            }
                            RetainedDestination(active = canvas == ProjectCanvas.Runbook) {
                                ProjectRunbook(
                                    project = current,
                                    expandedActionId = expandedActionId,
                                    onExpandedActionChange = { expandedActionId = it },
                                    onEditAction = { editingAction = EditingAction(current.id, it) },
                                    onNewAction = { editingAction = EditingAction(current.id, null) },
                                    onRunAction = { action ->
                                        onUpdateWorkspace {
                                            it.copy(
                                                lastActionProjectId = current.id,
                                                lastActionId = action.id,
                                                lastActionIdsByProject = it.lastActionIdsByProject + (current.id to action.id),
                                            )
                                        }
                                        val runId = services.actionRuns.run(current, action)
                                        onNotifyTerminalRun(runId)
                                    },
                                )
                            }
                            RetainedDestination(active = canvas == ProjectCanvas.Scratchpad) {
                                ProjectScratchpadEditor(
                                    services = services,
                                    projectId = current.id,
                                    persistedText = effectiveProjectWorkflow?.scratchpad.orEmpty(),
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                            RetainedDestination(active = canvas == ProjectCanvas.Worktrees) {
                                ProjectWorktrees(
                                    services = services,
                                    project = current,
                                    onOpenTask = { taskId ->
                                        selectedTaskId = taskId
                                        canvas = ProjectCanvas.Chat
                                        services.agentRuns.setChatViewing(taskId, viewing = true)
                                    },
                                    onOpenTerminalIn = { dir ->
                                        onNotifyTerminalRun(services.actionRuns.openShell(current, dir))
                                    },
                                    onRunActionIn = { action, dir ->
                                        onNotifyTerminalRun(services.actionRuns.run(current, action, dir))
                                    },
                                    onConfirm = { pendingConfirmation = it },
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                        }
                        ProjectChatToolbar(
                            project = current,
                            canvas = canvas,
                            tasksNeedAttention = projectTasks.any { task ->
                                task.workflowTaskId != null && task.status == AgentStatus.Blocked
                            },
                            tasksWorking = current.id in activeWorkflowProjectIds,
                            tasksUnread = current.id in unreadWorkflowProjectIds,
                            onCanvasChange = {
                                canvas = it
                                if (it != ProjectCanvas.Tasks) selectedWorkflowTaskId = null
                            },
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(top = 8.dp, end = 12.dp),
                        )
                        }
                    }
                }
            }
        }
        // Covers the moment the backend detaches and reattaches: the held list stays behind this,
        // so the switch reads as one deliberate transition instead of two list flashes.
        HostSwitchOverlay(
            // Only while Projects is on screen: this screen stays composed in the background, and
            // the overlay drops interop surfaces app-wide — including another page's mirror.
            visible = switchingHosts && active,
            // Blank for a sidebar-initiated switch, where the session already names the target.
            hostLabel = switchingHostLabel.ifBlank {
                remoteSession.target?.let(remoteSession::displayNameFor) ?: "another host"
            },
            leavingForLocal = switchingToHost == ProjectHost.Local,
            modifier = Modifier.matchParentSize(),
        )
        if (outdatedCliUpdates.isNotEmpty()) {
            CliUpdateSnackbarStack(
                items = outdatedCliUpdates,
                updating = updatingCliKinds,
                onUpdate = { item -> services.cliUpdates.startUpdate(item)?.let(onNotifyTerminalRun) },
                onDismiss = { services.cliUpdates.dismiss(it.kind, it.latestVersion) },
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = AndySpace.Space4),
            )
        }
    }
    CommandPalette(
        isOpen = commandPaletteOpen,
        onOpenChange = { commandPaletteOpen = it },
        items = commandPaletteItems,
        placeholder = "Search projects, chats, and transcripts",
        title = "Jump to",
        asyncSearch = { query, excludeChatIds ->
            services.agentRuns.searchTranscripts(query)
                .mapNotNull { hit ->
                    if (hit.taskId in excludeChatIds) return@mapNotNull null
                    // This palette can only open project-scoped chats; a top-level Agents chat
                    // (null projectId) would render but do nothing on select.
                    if (hit.projectId == null) return@mapNotNull null
                    val supporting = listOfNotNull(hit.projectName, hit.snippet)
                        .joinToString(" · ")
                        .ifBlank { null }
                    CommandPaletteItem(
                        id = "chat:${hit.taskId}",
                        label = hit.title.ifBlank { "Untitled chat" },
                        group = "Transcripts",
                        supporting = supporting,
                    )
                }
        },
        onSelect = { item ->
            when {
                item.id.startsWith("remote-project:") -> {
                    val key = item.id.removePrefix("remote-project:")
                    remoteProjectRows.firstOrNull { it.key == key }?.let(::openOtherHostProject)
                }
                item.id.startsWith("project:") -> {
                    val projectId = item.id.removePrefix("project:")
                    selectProject(projectId)
                    selectedWorkflowTaskId = null
                    canvas = ProjectCanvas.Chat
                }
                item.id.startsWith("chat:") -> {
                    val chatId = item.id.removePrefix("chat:")
                    val task = agentTasks.firstOrNull { it.id == chatId } ?: return@CommandPalette
                    val projectId = task.projectId ?: return@CommandPalette
                    selectProject(projectId)
                    selectedTaskId = chatId
                    selectedWorkflowTaskId = null
                    canvas = ProjectCanvas.Chat
                }
            }
        },
    )
    editingProject?.let { edit ->
        ProjectDialog(
            project = edit.project,
            existingProjects = config.projects,
            remotePaths = services.remoteSession.isRemote,
            onDismiss = { editingProject = null },
            onDelete = edit.project?.takeIf { it.source != ConfigSource.Repo }?.let { project ->
                {
                    editingProject = null
                    pendingConfirmation = PendingConfirmation(
                        title = "Delete workspace?",
                        message = "Removes \"${project.name}\", its workflows, scratchpad, actions, and agent sessions from Andy.",
                        confirmLabel = "Delete",
                    ) {
                        val sessions = agentTasks.filter { it.projectId == project.id }
                        scope.launch {
                            services.projectWorkflows.deleteProject(project.id)
                            services.kanban.deleteBoard(project.id)
                            sessions.forEach { task ->
                                runCatching {
                                    services.agentRuns.delete(task.id, task.ownsWorktree, force = true)
                                }
                            }
                            if (selectedProjectId == project.id) {
                                selectedProjectId = null
                                selectedTaskId = null
                            }
                            onConfigChange(config.copy(projects = config.projects.filterNot { it.id == project.id }))
                            services.plugins.emitEvent(
                                event = "workspace.closed",
                                data = mapOf(
                                    "workspace_id" to project.id,
                                    "workspace_label" to project.name,
                                ),
                                context = app.andy.model.PluginInvocationContext(
                                    workspaceId = project.id,
                                    workspaceLabel = project.name,
                                    workspaceCwd = project.contextDir,
                                ),
                            )
                        }
                    }
                }
            },
        ) { updated ->
            val previous = edit.project
            editingProject = null
            onConfigChange(
                config.copy(
                    projects = if (previous == null) {
                        config.projects + updated
                    } else {
                        config.projects.map { if (it.id == updated.id) updated else it }
                    },
                ),
            )
            val ctx = app.andy.model.PluginInvocationContext(
                workspaceId = updated.id,
                workspaceLabel = updated.name,
                workspaceCwd = updated.contextDir,
            )
            when {
                previous == null -> services.plugins.emitEvent(
                    event = "workspace.created",
                    data = mapOf(
                        "workspace_id" to updated.id,
                        "workspace_label" to updated.name,
                    ),
                    context = ctx,
                )
                previous.name != updated.name -> {
                    services.plugins.emitEvent(
                        event = "workspace.renamed",
                        data = mapOf(
                            "workspace_id" to updated.id,
                            "workspace_label" to updated.name,
                            "previous_label" to previous.name,
                        ),
                        context = ctx,
                    )
                    services.plugins.emitEvent(
                        event = "workspace.updated",
                        data = mapOf(
                            "workspace_id" to updated.id,
                            "workspace_label" to updated.name,
                        ),
                        context = ctx,
                    )
                }
                else -> services.plugins.emitEvent(
                    event = "workspace.updated",
                    data = mapOf(
                        "workspace_id" to updated.id,
                        "workspace_label" to updated.name,
                    ),
                    context = ctx,
                )
            }
        }
    }
    editingAction?.let { edit -> ActionDialog(config.projects, edit.projectId, edit.action, { editingAction = null }) { projectId, action -> editingAction = null; onConfigChange(config.copy(projects = config.projects.map { project -> if (project.id == projectId) project.copy(actions = project.actions.filterNot { it.id == action.id } + action) else project })) } }
    if (specEditorOpen && project != null && effectiveProjectWorkflow != null) {
        SpecTaskDialog(
            services = services,
            project = project,
            workflow = effectiveProjectWorkflow,
            existing = editingSpec,
            cliStatuses = agentCliStatuses,
            prefilledTitle = specEditorSeed?.title.orEmpty(),
            prefilledBrief = specEditorSeed?.brief.orEmpty(),
            onDismiss = {
                specEditorOpen = false
                specEditorSeed = null
            },
            onSaved = { id ->
                specEditorOpen = false
                specEditorSeed = null
                selectedWorkflowTaskId = id
            },
        )
    }
    buildEditor?.let { seed ->
        if (project != null && effectiveProjectWorkflow != null) {
            BuildPairDialog(services, project, effectiveProjectWorkflow, seed, agentCliStatuses, onDismiss = { buildEditor = null }) { id ->
                buildEditor = null
                selectedWorkflowTaskId = id
            }
        }
    }
    if (profilesOpen && effectiveProjectWorkflow != null) {
        ProjectProfilesDialog(services, effectiveProjectWorkflow, agentCliStatuses) { profilesOpen = false }
    }
    pendingConfirmation?.let { confirmation ->
        ConfirmationDialog(
            confirmation = confirmation,
            onDismiss = {
                pendingConfirmation = null
                confirmation.onCancel?.invoke()
            },
            onConfirm = {
                pendingConfirmation = null
                confirmation.onConfirm()
            },
        )
    }
}

@Composable
fun ActionsScreen(
    services: AndyServices,
    config: ActionsConfig,
    onConfigChange: (ActionsConfig) -> Unit,
    agentTasks: List<AgentTask>,
    showIntroduction: Boolean = false,
    onIntroductionComplete: () -> Unit = {},
    preferredProjectId: String? = null,
    onPreferredProjectChange: (String) -> Unit = {},
    workspaceReady: Boolean = true,
    active: Boolean = true,
    initialWorkflowTaskId: String? = null,
    initialCanvasLabel: String? = null,
    requestedAgentTaskId: String? = null,
    requestedProjectId: String? = null,
    onRequestedAgentTaskConsumed: () -> Unit = {},
    onNotifyTerminalRun: (String) -> Unit = {},
    workspaceState: WorkspaceState = WorkspaceState(),
    onUpdateWorkspace: ((WorkspaceState) -> WorkspaceState) -> Unit = {},
    onViewedTaskChange: (String?) -> Unit = {},
) {
    if (showIntroduction) {
        ProjectsIntroduction(onComplete = onIntroductionComplete)
    } else {
        ProjectCockpit(
            services = services,
            incomingConfig = config,
            onConfigChange = onConfigChange,
            agentTasks = agentTasks,
            preferredProjectId = preferredProjectId,
            onPreferredProjectChange = onPreferredProjectChange,
            workspaceReady = workspaceReady,
            initialWorkflowTaskId = initialWorkflowTaskId,
            initialCanvasLabel = initialCanvasLabel,
            requestedAgentTaskId = requestedAgentTaskId,
            requestedProjectId = requestedProjectId,
            onRequestedAgentTaskConsumed = onRequestedAgentTaskConsumed,
            onNotifyTerminalRun = onNotifyTerminalRun,
            active = active,
            workspaceState = workspaceState,
            onUpdateWorkspace = onUpdateWorkspace,
            onViewedTaskChange = onViewedTaskChange,
        )
    }
}

@Composable
private fun ProjectSectionHeader(
    title: String,
    count: Int,
    expanded: Boolean,
    onToggle: () -> Unit,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            Modifier
                .weight(1f)
                .clickable(onClick = onToggle)
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                if (expanded) "v" else ">",
                color = TextSecondary,
                fontFamily = MonoFont,
                fontSize = 11.sp,
                modifier = Modifier.width(10.dp),
            )
            Text(
                title,
                color = TextSecondary,
                fontFamily = MonoFont,
                fontWeight = FontWeight.SemiBold,
                fontSize = 11.sp,
            )
            Text(
                "($count)",
                color = TextSecondary.copy(alpha = 0.72f),
                fontFamily = MonoFont,
                fontSize = 11.sp,
            )
        }
        trailing()
    }
}

@Composable
private fun ProjectsSidebarHeader(
    onOpenSearch: () -> Unit,
    onNew: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = AndySpace.Space1, vertical = AndySpace.Space1),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Projects",
                color = TextPrimary,
                fontFamily = DisplayFont,
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                SearchGlyphButton(
                    active = false,
                    onClick = onOpenSearch,
                )
                PlusGlyphButton(onClick = onNew)
            }
        }
    }
}

@Composable
private fun SearchGlyphButton(
    active: Boolean,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val tint = when {
        active -> TextPrimary.copy(alpha = 0.9f)
        hovered -> TextSecondary.copy(alpha = 0.9f)
        else -> TextSecondary.copy(alpha = 0.62f)
    }
    HeaderGlyphButton(onClick = onClick, interactionSource = interactionSource, contentDescription = "Search projects") {
        LucideIcon(Lucide.Search, tint, Modifier.size(14.dp))
    }
}

@Composable
private fun PlusGlyphButton(onClick: () -> Unit) {
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val tint = when {
        hovered -> TextPrimary.copy(alpha = 0.9f)
        else -> TextSecondary.copy(alpha = 0.62f)
    }
    HeaderGlyphButton(onClick = onClick, interactionSource = interactionSource, contentDescription = "New project") {
        LucideIcon(Lucide.Plus, tint, Modifier.size(14.dp))
    }
}

@Composable
private fun HeaderGlyphButton(
    onClick: () -> Unit,
    interactionSource: MutableInteractionSource,
    contentDescription: String,
    content: @Composable () -> Unit,
) {
    Box(
        Modifier
            .size(28.dp)
            .clip(AndyShape.Interactive)
            .hoverable(interactionSource)
            .clickable(onClick = onClick)
            .semantics {
                this.contentDescription = contentDescription
                role = Role.Button
            },
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

@Composable
private fun ProjectFolderGlyph(
    expanded: Boolean,
    modifier: Modifier = Modifier,
) {
    LucideIcon(
        if (expanded) Lucide.FolderOpen else Lucide.Folder,
        TextSecondary.copy(alpha = 0.78f),
        modifier.size(16.dp),
    )
}

/**
 * Scrim shown while Andy detaches from one host and attaches to another. It also swallows input:
 * chats, terminals and runbooks behind it belong to the host being left, so clicking them during
 * the swap would act on a backend that is already going away.
 */
@Composable
private fun HostSwitchOverlay(
    visible: Boolean,
    hostLabel: String,
    leavingForLocal: Boolean,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(animationSpec = tween(HostSwitchFadeInMillis)),
        exit = fadeOut(animationSpec = tween(HostSwitchFadeOutMillis)),
        modifier = modifier,
    ) {
        // Terminals and mirrors are Swing/Metal interop hosts that paint above ordinary Compose
        // content — without this they would show through the scrim, still rendering the backend
        // that is being torn down.
        SuppressHeavyweightSurfacesWhileOpen()
        val blocker = remember { MutableInteractionSource() }
        Box(
            Modifier
                .fillMaxSize()
                .background(AndyColors.WindowBg.copy(alpha = 0.82f))
                .clickable(interactionSource = blocker, indication = null) {},
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(AndySpace.Space3),
            ) {
                ProjectActivityIndicator(22.dp)
                Text(
                    if (leavingForLocal) "Switching to $hostLabel" else "Connecting to $hostLabel",
                    color = TextPrimary,
                    fontFamily = DisplayFont,
                    fontWeight = FontWeight.Medium,
                    fontSize = 15.sp,
                )
                Text(
                    "Moving chats, terminals, and devices to this host.",
                    color = TextSecondary,
                    fontFamily = MonoFont,
                    fontSize = 11.sp,
                )
            }
        }
    }
}

/**
 * Projects list row for a project on a host other than the active one. The glyph + host name mark
 * where it lives; clicking switches Andy there, after which it becomes an ordinary project row.
 */
@Composable
private fun OtherHostProjectSidebarRow(
    row: OtherHostProjectRow,
    connecting: Boolean,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    // Stale rows came from the last successful scan — dim them so they read as "was here".
    val fade = if (row.stale) 0.55f else 1f
    val isLocal = row.host == ProjectHost.Local
    val tooltip = when {
        connecting && isLocal -> "Disconnecting from the remote host…"
        connecting -> "Connecting to ${row.hostLabel}…"
        row.stale -> "Last seen on ${row.hostLabel} — ${row.error ?: "host unreachable"}"
        isLocal -> "${row.project.contextDir.ifBlank { row.project.name }} on ${row.hostLabel} — " +
            "opens it by leaving the remote host"
        else -> "${row.project.contextDir.ifBlank { row.project.name }} on ${row.hostLabel} — opens over SSH"
    }
    Tooltip(tooltip, Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(AndyShape.Row)
                .background(if (hovered) AndyColors.SurfaceHover else Color.Transparent)
                .hoverable(interactionSource)
                .clickable(enabled = !connecting, onClick = onClick)
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AndySpace.Space2),
        ) {
            LucideIcon(
                if (isLocal) Lucide.Monitor else Lucide.Server,
                TextSecondary.copy(alpha = 0.78f * fade),
                Modifier.size(16.dp),
            )
            Column(Modifier.weight(1f)) {
                Text(
                    row.project.name,
                    color = TextSecondary.copy(alpha = fade),
                    fontFamily = DisplayFont,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    row.hostLabel,
                    color = TextSecondary.copy(alpha = 0.6f * fade),
                    fontFamily = DisplayFont,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (connecting) ProjectActivityIndicator(14.dp)
        }
    }
}

/** A saved host that answered with nothing — reported so its projects don't just disappear. */
@Composable
private fun RemoteHostUnavailableRow(hostLabel: String, error: String?) {
    Tooltip(error ?: "Host did not respond to a background scan", Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = AndySpace.Space2, vertical = AndySpace.Space1),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AndySpace.Space2),
        ) {
            LucideIcon(Lucide.Server, TextSecondary.copy(alpha = 0.4f), Modifier.size(16.dp))
            Text(
                "$hostLabel unavailable",
                color = TextSecondary.copy(alpha = 0.5f),
                fontFamily = DisplayFont,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private data class ProjectSidebarEntry(
    val project: ActionProject,
    val searchSessions: List<AgentTask>? = null,
)

private fun projectSidebarProjectMatches(query: String, project: ActionProject): Boolean {
    if (project.name.contains(query, ignoreCase = true)) return true
    if (project.contextDir.contains(query, ignoreCase = true)) return true
    if (project.actions.any { action ->
            action.name.contains(query, ignoreCase = true) || action.command.contains(query, ignoreCase = true)
        }) {
        return true
    }
    if (project.notes.any { note ->
            note.title.contains(query, ignoreCase = true) || note.body.contains(query, ignoreCase = true)
        }) {
        return true
    }
    return false
}

private fun projectSidebarTaskMatches(query: String, task: AgentTask): Boolean {
    val fields = buildList {
        add(task.title)
        add(task.prompt)
        task.latestPrompt?.let(::add)
        task.goal?.let(::add)
        task.completedResultText?.let(::add)
        task.continuationPrompt?.let(::add)
        task.completedPlanText?.let(::add)
        task.branchName?.let(::add)
        task.errorMessage?.let(::add)
        task.model?.let(::add)
        addAll(task.queuedFollowUps.map { it.text })
        addAll(task.skills.map { it.name })
        addAll(task.skills.mapNotNull { it.description.takeIf(String::isNotBlank) })
    }
    return fields.any { it.contains(query, ignoreCase = true) }
}

@Composable
private fun ProjectMonogram(
    name: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier
            .size(24.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(if (selected) AndyColors.OrangeSubtle else AndyColors.SurfaceHover),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            name.firstOrNull()?.uppercase() ?: "?",
            color = if (selected) AndyColors.Orange else TextSecondary,
            fontFamily = MonoFont,
            fontWeight = FontWeight.SemiBold,
            fontSize = 11.sp,
        )
    }
}

@Composable
private fun WorktreeBranchGlyph(modifier: Modifier = Modifier) {
    LucideIcon(Lucide.GitBranch, TextSecondary, modifier.size(14.dp))
}

@Composable
private fun ProjectsSidebarFooter() {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = AndySpace.Space1, bottom = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "Local only",
            color = TextSecondary.copy(alpha = 0.48f),
            fontFamily = DisplayFont,
            fontSize = 10.sp,
        )
    }
}

@Composable
private fun ProjectSessionGroup(
    project: ActionProject,
    selected: Boolean,
    hasUnread: Boolean,
    hasActiveWorkflow: Boolean,
    sessions: List<AgentTask>,
    pinPriority: Boolean,
    selectedSessionId: String?,
    sessionsCollapsed: Boolean,
    viewingArchived: Boolean,
    archivedCount: Int,
    showMore: Boolean,
    onToggleProject: () -> Unit,
    onOpenSession: (AgentTask) -> Unit,
    onMarkSessionUnread: (AgentTask) -> Unit,
    onArchiveSession: (AgentTask) -> Unit,
    onUnarchiveSession: (AgentTask) -> Unit,
    onDeleteSession: (AgentTask) -> Unit,
    onShowMore: () -> Unit,
    onToggleArchived: () -> Unit,
    onNewChat: () -> Unit,
    onEditProject: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()

    Column(
        Modifier
            .fillMaxWidth()
            .padding(bottom = AndySpace.Space1),
        verticalArrangement = Arrangement.spacedBy(1.dp),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(AndyShape.Row)
                .background(
                    when {
                        selected && selectedSessionId == null -> AndyColors.SurfaceSelected
                        hovered -> AndyColors.SurfaceHover
                        else -> Color.Transparent
                    },
                )
                .hoverable(interactionSource)
                .clickable(onClick = onToggleProject)
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ProjectMonogram(project.name, selected = selected)
            Column(
                Modifier.weight(1f),
            ) {
                Text(
                    project.name,
                    color = if (selected) TextPrimary else TextPrimary.copy(alpha = 0.86f),
                    fontFamily = DisplayFont,
                    fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AndySpace.Space2),
            ) {
                if (hovered || selected) {
                    if (project.source != ConfigSource.Repo) {
                        Text(
                            "edit",
                            color = TextSecondary.copy(alpha = 0.72f),
                            fontFamily = DisplayFont,
                            fontSize = 11.sp,
                            modifier = Modifier.clickable(onClick = onEditProject),
                        )
                    }
                    NewProjectChatButton(onClick = onNewChat, size = 15.dp)
                }
                if (hasActiveWorkflow) ProjectActivityIndicator(12.dp)
                if (hasUnread) UnreadDot()
            }
        }
        AnimatedVisibility(
            visible = !sessionsCollapsed,
            enter = fadeIn(tween(120)) + expandVertically(tween(160)),
            exit = fadeOut(tween(90)) + shrinkVertically(tween(140)),
        ) {
            Column(
                Modifier.padding(start = 4.dp, top = 1.dp),
                verticalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                val prioritySessions = if (pinPriority) sessions.filter { it.isPriorityChat() } else emptyList()
                val restSessions = if (pinPriority) sessions.filterNot { it.isPriorityChat() } else sessions
                if (prioritySessions.isNotEmpty()) {
                    ChatInboxSectionLabel("Priority")
                    ProjectSessionRows(
                        tasks = prioritySessions,
                        selectedSessionId = selectedSessionId,
                        viewingArchived = viewingArchived,
                        onOpenSession = onOpenSession,
                        onMarkSessionUnread = onMarkSessionUnread,
                        onArchiveSession = onArchiveSession,
                        onUnarchiveSession = onUnarchiveSession,
                        onDeleteSession = onDeleteSession,
                    )
                    if (restSessions.isNotEmpty()) {
                        ChatInboxSectionLabel("Recent")
                    }
                }
                ProjectSessionRows(
                    tasks = restSessions,
                    selectedSessionId = selectedSessionId,
                    viewingArchived = viewingArchived,
                    onOpenSession = onOpenSession,
                    onMarkSessionUnread = onMarkSessionUnread,
                    onArchiveSession = onArchiveSession,
                    onUnarchiveSession = onUnarchiveSession,
                    onDeleteSession = onDeleteSession,
                )
                if (showMore) {
                    Text(
                        "Show more",
                        color = Cyan.copy(alpha = 0.78f),
                        fontFamily = DisplayFont,
                        fontSize = 11.sp,
                        modifier = Modifier
                            .padding(start = AndySpace.Space2)
                            .clickable(onClick = onShowMore)
                            .padding(vertical = 2.dp),
                    )
                }
                if (archivedCount > 0 || viewingArchived) {
                    Text(
                        if (viewingArchived) "Back to chats" else "Archived ($archivedCount)",
                        color = TextSecondary.copy(alpha = 0.62f),
                        fontFamily = DisplayFont,
                        fontSize = 11.sp,
                        modifier = Modifier
                            .padding(start = AndySpace.Space2)
                            .clickable(onClick = onToggleArchived)
                            .padding(vertical = 2.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ProjectSessionRows(
    tasks: List<AgentTask>,
    selectedSessionId: String?,
    viewingArchived: Boolean,
    onOpenSession: (AgentTask) -> Unit,
    onMarkSessionUnread: (AgentTask) -> Unit,
    onArchiveSession: (AgentTask) -> Unit,
    onUnarchiveSession: (AgentTask) -> Unit,
    onDeleteSession: (AgentTask) -> Unit,
) {
    tasks.forEach { task ->
        ProjectSessionRow(
            task = task,
            selected = task.id == selectedSessionId,
            onOpen = { onOpenSession(task) },
            onMarkUnread = { onMarkSessionUnread(task) },
            onArchive = {
                if (viewingArchived) onUnarchiveSession(task) else onArchiveSession(task)
            },
            archiveLabel = if (viewingArchived) "Unarchive" else "Archive",
            onDelete = { onDeleteSession(task) },
        )
    }
}

@Composable
private fun ProjectSessionRow(
    task: AgentTask,
    selected: Boolean,
    onOpen: () -> Unit,
    onMarkUnread: () -> Unit,
    onArchive: () -> Unit,
    archiveLabel: String = "Archive",
    onDelete: () -> Unit,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val copyText = rememberCopyText()
    Box(Modifier.fillMaxWidth()) {
        ChatSessionSidebarRow(
            task = task,
            selected = selected,
            onClick = onOpen,
            showAgentIcon = false,
            showRelativeAge = true,
            // Tags/glyphs take layout width (like Agents inbox) so they never paint over the title or age.
            trailing = when {
                task.status == AgentStatus.Blocked -> {
                    { StatusTag("blocked", Red) }
                }
                else -> null
            },
            modifier = Modifier
                .fillMaxWidth()
                .pointerInput(task.id) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            if (event.type != PointerEventType.Press) continue
                            val change = event.changes.firstOrNull() ?: continue
                            if (event.buttons.isSecondaryPressed) {
                                menuExpanded = true
                                change.consume()
                            }
                        }
                    }
                },
            endOverlay = { hovered ->
                SessionRowEndOverlay(
                    hovered = hovered,
                    onDelete = onDelete,
                )
            },
        )
        DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { menuExpanded = false },
            containerColor = PanelSoft,
        ) {
            DropdownMenuItem(
                text = { Text("Mark as unread", color = TextPrimary, fontFamily = MonoFont, fontSize = 12.sp) },
                onClick = {
                    menuExpanded = false
                    onMarkUnread()
                },
                enabled = !task.unread,
            )
            DropdownMenuItem(
                text = { Text(archiveLabel, color = TextPrimary, fontFamily = MonoFont, fontSize = 12.sp) },
                onClick = {
                    menuExpanded = false
                    onArchive()
                },
                enabled = archiveLabel == "Unarchive" || !task.isActive,
            )
            DropdownMenuItem(
                text = { Text("Copy chat ID", color = TextPrimary, fontFamily = MonoFont, fontSize = 12.sp) },
                onClick = {
                    menuExpanded = false
                    copyText(task.id)
                },
            )
            DropdownMenuItem(
                text = { Text("Delete", color = Red, fontFamily = MonoFont, fontSize = 12.sp) },
                onClick = {
                    menuExpanded = false
                    onDelete()
                },
            )
        }
    }
}

@Composable
private fun SessionRowEndOverlay(
    hovered: Boolean,
    onDelete: () -> Unit,
) {
    // The caller swaps this into the age slot, so the delete control replaces the timestamp
    // instead of covering nearby row content.
    if (!hovered) return
    SessionRowDeleteButton(onClick = onDelete)
}

/**
 * Floating project navigator. Collapsed, it is a compact pill in the top-right strip; when
 * opened it becomes a small card of project destinations like a workspace details popover.
 * Selecting a destination navigates and collapses the card so chat content stays unobstructed.
 */
@Composable
private fun ProjectChatToolbar(
    project: ActionProject,
    canvas: ProjectCanvas,
    tasksNeedAttention: Boolean,
    tasksWorking: Boolean,
    tasksUnread: Boolean,
    onCanvasChange: (ProjectCanvas) -> Unit,
    modifier: Modifier = Modifier,
) {
    val uriHandler = LocalUriHandler.current
    var githubUrl by remember(project.contextDir) { mutableStateOf<String?>(null) }
    LaunchedEffect(project.contextDir) {
        githubUrl = detectGithubRepositoryUrl(project.contextDir)
    }
    // Starts collapsed; only explicit header/pill clicks change the state.
    var expanded by remember { mutableStateOf(false) }
    val surface = AndyColors.SurfacePopover
    val shape = RoundedCornerShape(AndyRadius.Sheet)
    val hasTaskBadge = tasksNeedAttention || tasksWorking || tasksUnread

    Box(modifier) {
        if (!expanded) {
            Row(
                Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(surface)
                    .border(1.dp, PaneDividerTint, RoundedCornerShape(10.dp))
                    .clickable(role = Role.Button) { expanded = true }
                    .semantics { contentDescription = "Open project navigation" }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                LucideIcon(projectCanvasIcon(canvas), TextSecondary, Modifier.size(14.dp))
                Text(
                    canvas.label,
                    color = TextPrimary,
                    fontFamily = DisplayFont,
                    fontWeight = FontWeight.Medium,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    maxLines = 1,
                )
                if (canvas == ProjectCanvas.Tasks && hasTaskBadge) {
                    ProjectNavTaskBadges(
                        tasksNeedAttention = tasksNeedAttention,
                        tasksWorking = tasksWorking,
                        tasksUnread = tasksUnread,
                    )
                }
                LucideIcon(Lucide.ChevronDown, TextSecondary, Modifier.size(12.dp))
            }
        } else {
            Column(
                Modifier
                    .width(ProjectNavigatorWidth)
                    .shadow(16.dp, shape, clip = false)
                    .clip(shape)
                    .background(surface)
                    .border(1.dp, PaneDividerTint, shape)
                    .padding(6.dp),
                verticalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(AndyShape.Interactive)
                        .clickable(role = Role.Button) { expanded = false }
                        .semantics { contentDescription = "Close project navigation" }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    LucideIcon(Lucide.Folder, TextPrimary, Modifier.size(14.dp))
                    Text(
                        project.name,
                        color = TextPrimary,
                        fontFamily = DisplayFont,
                        fontWeight = FontWeight.Medium,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    LucideIcon(Lucide.ChevronUp, TextSecondary, Modifier.size(12.dp))
                }
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                        .height(1.dp)
                        .background(PaneDividerTint),
                )
                ProjectCanvas.entries.forEach { item ->
                    val selected = item == canvas
                    ProjectNavEntry(
                        label = item.label,
                        icon = projectCanvasIcon(item),
                        selected = selected,
                        showTasksBadge = item == ProjectCanvas.Tasks && hasTaskBadge,
                        tasksNeedAttention = tasksNeedAttention,
                        tasksWorking = tasksWorking,
                        tasksUnread = tasksUnread,
                        onClick = {
                            if (!selected) onCanvasChange(item)
                        },
                    )
                }
                githubUrl?.let { url ->
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                            .height(1.dp)
                            .background(PaneDividerTint),
                    )
                    ProjectNavEntry(
                        label = "GitHub",
                        icon = Lucide.ExternalLink,
                        selected = false,
                        showTasksBadge = false,
                        tasksNeedAttention = false,
                        tasksWorking = false,
                        tasksUnread = false,
                        onClick = {
                            uriHandler.openUri(url)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun ProjectNavEntry(
    label: String,
    icon: String,
    selected: Boolean,
    showTasksBadge: Boolean,
    tasksNeedAttention: Boolean,
    tasksWorking: Boolean,
    tasksUnread: Boolean,
    onClick: () -> Unit,
) {
    val interaction = remember(label) { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Row(
        Modifier
            .fillMaxWidth()
            .height(30.dp)
            .clip(AndyShape.Interactive)
            .background(
                when {
                    selected -> AndyColors.SurfaceSelected
                    hovered -> AndyColors.SurfaceHover
                    else -> Color.Transparent
                },
                AndyShape.Interactive,
            )
            .hoverable(interaction)
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        LucideIcon(
            icon,
            if (selected) TextPrimary else TextSecondary,
            Modifier.size(14.dp),
        )
        Text(
            label,
            color = if (selected) TextPrimary else TextSecondary,
            fontFamily = DisplayFont,
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (showTasksBadge) {
            ProjectNavTaskBadges(
                tasksNeedAttention = tasksNeedAttention,
                tasksWorking = tasksWorking,
                tasksUnread = tasksUnread,
            )
        }
    }
}

@Composable
private fun ProjectNavTaskBadges(
    tasksNeedAttention: Boolean,
    tasksWorking: Boolean,
    tasksUnread: Boolean,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AndySpace.Space1),
    ) {
        if (tasksNeedAttention) {
            Box(
                Modifier
                    .size(6.dp)
                    .background(Red, CircleShape)
                    .semantics { contentDescription = "Task waiting for input" },
            )
        }
        if (tasksWorking) {
            ProjectActivityIndicator(12.dp)
        }
        if (tasksUnread) {
            UnreadDot(
                Modifier.semantics { contentDescription = "Unread completed stage" },
            )
        }
    }
}

private fun projectCanvasIcon(canvas: ProjectCanvas): String = when (canvas) {
    ProjectCanvas.Chat -> Lucide.MessageSquare
    ProjectCanvas.Timeline -> Lucide.AlignJustify
    ProjectCanvas.Tasks -> Lucide.Check
    ProjectCanvas.Artifacts -> Lucide.Folder
    ProjectCanvas.Automations -> Lucide.RefreshCw
    ProjectCanvas.Kanban -> Lucide.LayoutGrid
    ProjectCanvas.Runbook -> Lucide.FileText
    ProjectCanvas.Scratchpad -> Lucide.Pencil
    ProjectCanvas.Worktrees -> Lucide.GitBranch
}

@Composable
private fun SessionRowDeleteButton(onClick: () -> Unit) {
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val tint = when {
        hovered -> Red.copy(alpha = 0.92f)
        else -> TextSecondary.copy(alpha = 0.72f)
    }
    Box(
        Modifier
            .size(20.dp)
            .clip(RoundedCornerShape(4.dp))
            .hoverable(interactionSource)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick,
            )
            .semantics {
                contentDescription = "Delete chat"
                role = Role.Button
            },
        contentAlignment = Alignment.Center,
    ) {
        LucideIcon(Lucide.Trash2, tint, Modifier.size(12.dp))
    }
}

/**
 * Trailing arrow for a tab that leaves the app. Kept at 9.dp so it does not grow the tab
 * and lift its label off the shared baseline of a bottom-aligned tab row.
 */
@Composable
internal fun ExternalLinkTabIcon() {
    LucideIcon(Lucide.ExternalLink, TextSecondary, Modifier.size(9.dp))
}

@Composable
private fun NewProjectChatButton(onClick: () -> Unit, size: androidx.compose.ui.unit.Dp = 19.dp) {
    LucideIcon(
        Lucide.SquarePen,
        Cyan,
        modifier = Modifier
            .size(size)
            .semantics { role = Role.Button }
            .testTag("project-new-chat")
            .clickable(onClick = onClick),
        contentDescription = "Start new chat",
    )
}

@Composable
private fun ProjectWorktrees(
    services: AndyServices,
    project: ActionProject,
    onOpenTask: (String) -> Unit,
    onOpenTerminalIn: (String) -> Unit,
    onRunActionIn: (ProjectAction, String) -> Unit,
    onConfirm: (PendingConfirmation) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val copyText = rememberCopyText()
    var nodes by remember(project.id) { mutableStateOf<List<WorktreeNode>>(emptyList()) }
    var loading by remember(project.id) { mutableStateOf(true) }
    var refreshTick by remember(project.id) { mutableStateOf(0) }
    var actionError by remember(project.id) { mutableStateOf<String?>(null) }

    suspend fun reload() {
        loading = true
        nodes = services.agentRuns.worktreeTree(project.contextDir)
        loading = false
    }

    fun deleteWorktree(taskId: String) {
        scope.launch {
            when (val outcome = services.agentRuns.delete(taskId, removeWorktree = true)) {
                WorktreeDeleteOutcome.Deleted -> {
                    actionError = null
                    refreshTick += 1
                }
                is WorktreeDeleteOutcome.BlockedByChildren -> {
                    val childList = outcome.children.joinToString("\n") { child ->
                        "• ${child.title} (${child.branch})"
                    }
                    onConfirm(
                        PendingConfirmation(
                            title = "Delete worktree with children?",
                            message = "This worktree still has nested children:\n$childList\n\nDelete anyway? Child worktrees become roots and keep their branches.",
                            confirmLabel = "Delete anyway",
                        ) {
                            scope.launch {
                                services.agentRuns.delete(taskId, removeWorktree = true, force = true)
                                actionError = null
                                refreshTick += 1
                            }
                        },
                    )
                }
            }
        }
    }

    LaunchedEffect(project.id, project.contextDir, refreshTick) {
        reload()
    }

    val rows = remember(nodes) { worktreeDisplayRows(nodes) }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Worktrees", color = TextPrimary, fontFamily = DisplayFont, fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
                Text(
                    "Andy-tracked lineage plus anything `git worktree list` still sees.",
                    color = TextSecondary,
                    fontFamily = MonoFont,
                    fontSize = 10.sp,
                )
            }
            OutlinedButton(onClick = { refreshTick += 1 }) { Text("refresh", fontSize = 11.sp) }
        }
        actionError?.let { error ->
            Text(error, color = Red, fontFamily = MonoFont, fontSize = 11.sp)
        }
        when {
            loading && nodes.isEmpty() -> {
                Text("loading worktrees…", color = TextSecondary, fontFamily = MonoFont, fontSize = 12.sp)
            }
            rows.isEmpty() -> EmptyState("No worktrees found for this project")
            else -> {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(rows, key = { it.node.path }) { row ->
                        WorktreeTreeRow(
                            row = row,
                            project = project,
                            services = services,
                            onOpenTask = onOpenTask,
                            onOpenTerminalIn = onOpenTerminalIn,
                            onRunActionIn = onRunActionIn,
                            onCopyPath = { copyText(it) },
                            onMerge = { taskId, sourcePath, branch, targetDir, targetLabel ->
                                onConfirm(
                                    PendingConfirmation(
                                        title = "Apply worktree?",
                                        message = "Apply `$branch` into `$targetLabel` as uncommitted working-tree changes?\n\nNothing is committed on your branch. On success, the worktree and its chat will be deleted.",
                                        confirmLabel = "Apply & delete",
                                    ) {
                                        scope.launch {
                                            when (
                                                val outcome = services.agentRuns.mergeBranch(
                                                    targetDir = targetDir,
                                                    branch = branch,
                                                    sourceWorktreePath = sourcePath,
                                                )
                                            ) {
                                                WorktreeMergeOutcome.Applied -> {
                                                    actionError = null
                                                    deleteWorktree(taskId)
                                                }
                                                is WorktreeMergeOutcome.Conflicts -> {
                                                    val detail = outcome.detail.trim().take(600)
                                                    onConfirm(
                                                        PendingConfirmation(
                                                            title = "Merge has conflicts",
                                                            message = buildString {
                                                                append("Git reported conflicts while applying `$branch`.")
                                                                if (detail.isNotBlank()) {
                                                                    append("\n\n")
                                                                    append(detail)
                                                                }
                                                                append("\n\nKeep the conflicted files in `$targetLabel` so you can resolve them? Cancel aborts and leaves that checkout unchanged. The worktree is left in place either way.")
                                                            },
                                                            confirmLabel = "Keep conflicts",
                                                            onCancel = {
                                                                scope.launch {
                                                                    services.agentRuns.abortMerge(targetDir)
                                                                        .onFailure { error ->
                                                                            actionError = error.message?.ifBlank { null }
                                                                                ?: "git merge --abort failed"
                                                                        }
                                                                }
                                                            },
                                                        ) {
                                                            actionError = "Conflicts kept in `$targetLabel` — resolve them, then commit."
                                                            refreshTick += 1
                                                        },
                                                    )
                                                }
                                                is WorktreeMergeOutcome.Failed -> {
                                                    actionError = outcome.detail.ifBlank { "git merge failed" }
                                                }
                                            }
                                        }
                                    },
                                )
                            },
                            onDelete = ::deleteWorktree,
                        )
                    }
                }
            }
        }
    }
}

private data class WorktreeDisplayRow(val node: WorktreeNode, val depth: Int, val parent: WorktreeNode?)

private fun worktreeDisplayRows(nodes: List<WorktreeNode>): List<WorktreeDisplayRow> {
    if (nodes.isEmpty()) return emptyList()
    val byTaskId = nodes.mapNotNull { node -> node.taskId?.let { it to node } }.toMap()
    val childrenByParent = nodes
        .filter { it.parentTaskId != null }
        .groupBy { it.parentTaskId }
    val roots = nodes.filter { node ->
        node.isMain || node.parentTaskId == null || node.parentTaskId !in byTaskId
    }.sortedWith(compareByDescending<WorktreeNode> { it.isMain }.thenBy { it.branch.orEmpty() }.thenBy { it.path })
    val rows = mutableListOf<WorktreeDisplayRow>()
    val visited = mutableSetOf<String>()
    fun walk(node: WorktreeNode, depth: Int, parent: WorktreeNode?) {
        if (!visited.add(node.path)) return
        rows += WorktreeDisplayRow(node, depth, parent)
        val children = childrenByParent[node.taskId].orEmpty()
            .sortedWith(compareBy({ it.branch.orEmpty() }, { it.path }))
        children.forEach { child -> walk(child, depth + 1, node) }
    }
    roots.forEach { walk(it, 0, null) }
    nodes.filter { it.path !in visited }
        .sortedBy { it.path }
        .forEach { walk(it, 0, null) }
    return rows
}

@Composable
private fun WorktreeTreeRow(
    row: WorktreeDisplayRow,
    project: ActionProject,
    services: AndyServices,
    onOpenTask: (String) -> Unit,
    onOpenTerminalIn: (String) -> Unit,
    onRunActionIn: (ProjectAction, String) -> Unit,
    onCopyPath: (String) -> Unit,
    onMerge: (taskId: String, sourcePath: String, branch: String, targetDir: String, targetLabel: String) -> Unit,
    onDelete: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val node = row.node
    val taskId = node.taskId
    val branch = node.branch
    val indent = (row.depth * 16).dp
    var runMenuOpen by remember(node.path) { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(start = indent)
            .background(AndyColors.Neutral900.copy(alpha = 0.72f), RoundedCornerShape(AndyRadius.Control))
            .border(1.dp, PaneDividerTint, RoundedCornerShape(AndyRadius.Control))
            .then(
                if (taskId != null) {
                    Modifier.clickable { onOpenTask(taskId) }
                } else {
                    Modifier
                },
            )
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                node.branch ?: "detached HEAD",
                color = TextPrimary,
                fontFamily = MonoFont,
                fontWeight = FontWeight.SemiBold,
                fontSize = 12.sp,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (node.isMain) StatusTag("main", Cyan)
            if (!node.tracked) StatusTag("untracked", Rust)
            node.taskTitle?.takeIf { it.isNotBlank() }?.let { title ->
                Text(
                    title,
                    color = TextSecondary,
                    fontFamily = MonoFont,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Text(
            node.path,
            color = TextSecondary,
            fontFamily = MonoFont,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.clickable { onCopyPath(node.path) },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // Testing a worktree shouldn't mean leaving Andy: both of these spawn in node.path.
            OutlinedButton(
                onClick = { onOpenTerminalIn(node.path) },
                modifier = Modifier.height(28.dp).testTag("worktree-terminal"),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
            ) { Text("terminal", fontSize = 10.sp) }
            if (project.actions.isNotEmpty()) {
                Box {
                    OutlinedButton(
                        onClick = { runMenuOpen = true },
                        modifier = Modifier.height(28.dp).testTag("worktree-run"),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                    ) { Text("run…", fontSize = 10.sp) }
                    DropdownMenu(expanded = runMenuOpen, onDismissRequest = { runMenuOpen = false }) {
                        project.actions.forEach { action ->
                            DropdownMenuItem(
                                text = { Text(action.name, fontFamily = MonoFont, fontSize = 11.sp) },
                                onClick = {
                                    runMenuOpen = false
                                    onRunActionIn(action, node.path)
                                },
                            )
                        }
                    }
                }
            }
            if (taskId != null) {
                OutlinedButton(
                    onClick = { onOpenTask(taskId) },
                    modifier = Modifier.height(28.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                ) { Text("open chat", fontSize = 10.sp) }
            }
            OutlinedButton(
                onClick = { onCopyPath(node.path) },
                modifier = Modifier.height(28.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
            ) { Text("copy path", fontSize = 10.sp) }
            if (node.tracked && !node.isMain && taskId != null && branch != null) {
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            // Nested worktrees merge into their parent checkout, not the project root.
                            val targetDir = row.parent?.path ?: project.contextDir
                            val targetLabel = services.agentRuns.currentBranch(targetDir) ?: "HEAD"
                            onMerge(taskId, node.path, branch, targetDir, targetLabel)
                        }
                    },
                    modifier = Modifier.height(28.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                ) { Text("merge", fontSize = 10.sp) }
                OutlinedButton(
                    onClick = { onDelete(taskId) },
                    modifier = Modifier.height(28.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                ) { Text("delete", fontSize = 10.sp, color = Red) }
            }
        }
    }
}

@Composable
private fun ProjectRunbook(
    project: ActionProject,
    expandedActionId: String?,
    onExpandedActionChange: (String?) -> Unit,
    onEditAction: (ProjectAction) -> Unit,
    onNewAction: () -> Unit,
    onRunAction: (ProjectAction) -> Unit,
) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("Runbook", color = TextPrimary, fontFamily = DisplayFont, fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
            Button(onClick = onNewAction) { Text("Add action") }
        }
        if (project.actions.isEmpty() && project.notes.isEmpty()) {
            EmptyState("Add the commands you use most")
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (project.actions.isNotEmpty()) {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f, fill = false)) {
                    items(project.actions, key = { it.id }) { action ->
                        val expanded = expandedActionId == action.id
                        Column(
                            Modifier.fillMaxWidth()
                                .background(if (expanded) AndyColors.OrangeSubtle else AndyColors.Neutral900.copy(alpha = 0.72f), RoundedCornerShape(AndyRadius.Control))
                                .border(1.dp, if (expanded) AndyColors.OrangeBorder.copy(alpha = 0.58f) else PaneDividerTint, RoundedCornerShape(AndyRadius.Control))
                                .clickable { onExpandedActionChange(if (expanded) null else action.id) }
                                .animateContentSize(animationSpec = tween(220))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                ActionIcon(action.icon, Rust, Modifier.size(14.dp))
                                Text(action.name, color = TextPrimary, fontFamily = DisplayFont, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                                if (action.source == ConfigSource.Repo) {
                                    RepoSourceBadge()
                                    OutlinedButton(onClick = {}, enabled = false) { Text("Edit") }
                                } else {
                                    OutlinedButton(onClick = { onEditAction(action) }) { Text("Edit") }
                                }
                                Button(onClick = { onRunAction(action) }) { Text("Run") }
                            }
                            AnimatedVisibility(
                                visible = expanded,
                                enter = fadeIn(tween(160)) + expandVertically(tween(220)),
                                exit = fadeOut(tween(100)) + shrinkVertically(tween(160)),
                            ) {
                                Text(action.command, color = TextSecondary, fontFamily = MonoFont, fontSize = 10.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
            if (project.notes.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Notes", color = TextPrimary, fontFamily = DisplayFont, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                    project.notes.forEach { note ->
                        Row(
                            Modifier.fillMaxWidth()
                                .background(AndyColors.Neutral900.copy(alpha = 0.72f), RoundedCornerShape(AndyRadius.Control))
                                .border(1.dp, PaneDividerTint, RoundedCornerShape(AndyRadius.Control))
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            AndyCheckbox(
                                checked = note.completed,
                                onCheckedChange = null,
                                enabled = note.source != ConfigSource.Repo,
                            )
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(note.title, color = TextPrimary, fontFamily = MonoFont, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                    if (note.source == ConfigSource.Repo) {
                                        RepoSourceBadge()
                                    }
                                }
                                if (note.body.isNotBlank()) {
                                    Text(note.body, color = TextSecondary, fontFamily = MonoFont, fontSize = 10.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
        }
    }
}

@Composable
private fun ProjectDialog(
    project: ActionProject?,
    existingProjects: List<ActionProject>,
    onDismiss: () -> Unit,
    onDelete: (() -> Unit)? = null,
    remotePaths: Boolean = false,
    onSave: (ActionProject) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var name by remember(project?.id) { mutableStateOf(project?.name.orEmpty()) }
    var contextDir by remember(project?.id) { mutableStateOf(project?.contextDir.orEmpty()) }
    var envText by remember(project?.id) { mutableStateOf(project?.env?.toEnvText().orEmpty()) }
    val nextId = remember(existingProjects.size, name) { nextActionId("proj", name, existingProjects.map { it.id }.toSet()) }
    AndyAlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Panel,
        title = { Text(if (project == null) "New project" else "Edit project", color = TextPrimary, fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.width(660.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                LabeledField("Name", name, { name = it }, Modifier.fillMaxWidth())
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        if (remotePaths) "Context directory (remote path)" else "Context directory",
                        color = TextSecondary,
                        fontFamily = MonoFont,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 11.sp,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        TextField(
                            contextDir,
                            { contextDir = it },
                            readOnly = !remotePaths,
                            singleLine = true,
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = AndyLayout.FieldHeight),
                            textStyle = LocalTextStyle.current.copy(color = TextPrimary, fontFamily = MonoFont),
                            colors = fieldColors(),
                        )
                        if (!remotePaths) {
                            Button(
                                onClick = {
                                    scope.launch {
                                        pickDirectory(contextDir.ifBlank { null })?.let { contextDir = it }
                                    }
                                },
                                colors = primaryButtonColors(),
                            ) { Text("browse") }
                        }
                    }
                }
                LabeledField("Env (KEY=VALUE)", envText, { envText = it }, Modifier.fillMaxWidth(), singleLine = false, minHeight = 120.dp)
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(
                        ActionProject(
                            id = project?.id ?: nextId,
                            name = name.trim(),
                            contextDir = contextDir.trim(),
                            env = parseEnvLines(envText),
                            actions = project?.actions.orEmpty(),
                            notes = project?.notes.orEmpty(),
                        ),
                    )
                },
                enabled = project?.source != ConfigSource.Repo && name.isNotBlank() && contextDir.isNotBlank(),
                colors = primaryButtonColors(),
            ) { Text("Save") }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (onDelete != null && project?.source != ConfigSource.Repo) {
                    OutlinedButton(
                        onClick = onDelete,
                        colors = dangerOutlinedButtonColors(),
                    ) { Text("Delete") }
                }
                OutlinedButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
}

@Composable
private fun ActionDialog(projects: List<ActionProject>, initialProjectId: String, action: ProjectAction?, onDismiss: () -> Unit, onSave: (String, ProjectAction) -> Unit) {
    val scope = rememberCoroutineScope()
    var selectedProjectId by remember(action?.id, initialProjectId) { mutableStateOf(initialProjectId) }
    var name by remember(action?.id) { mutableStateOf(action?.name.orEmpty()) }
    var icon by remember(action?.id) { mutableStateOf(action?.icon ?: "run") }
    var command by remember(action?.id) { mutableStateOf(action?.command.orEmpty()) }
    var cwd by remember(action?.id) { mutableStateOf(action?.cwd.orEmpty()) }
    var envText by remember(action?.id) { mutableStateOf(action?.env?.toEnvText().orEmpty()) }
    val actionIds = projects.flatMap { it.actions }.map { it.id }.toSet()
    val nextId = remember(actionIds, name) { nextActionId("act", name, actionIds) }
    val iconOptions = listOf("run", "test", "debug", "build", "server", "deploy")
    AndyAlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Panel,
        title = { Text(if (action == null) "New action" else "Edit action", color = TextPrimary, fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.width(720.dp).heightIn(max = 640.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Project", color = TextSecondary, fontFamily = MonoFont, fontWeight = FontWeight.SemiBold, fontSize = 11.sp)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    projects.forEach { project -> FilterPill(project.name, project.id == selectedProjectId, Rust) { selectedProjectId = project.id } }
                }
                LabeledField("Name", name, { name = it }, Modifier.fillMaxWidth())
                Text("Icon", color = TextSecondary, fontFamily = MonoFont, fontWeight = FontWeight.SemiBold, fontSize = 11.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    iconOptions.forEach { option ->
                        FilterPill(
                            option,
                            icon == option,
                            Rust,
                            leadingContent = {
                                ActionIcon(option, Rust, Modifier.size(12.dp))
                            },
                        ) { icon = option }
                    }
                }
                LabeledField("Command", command, { command = it }, Modifier.fillMaxWidth(), singleLine = false, minHeight = 130.dp)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Cwd override", color = TextSecondary, fontFamily = MonoFont, fontWeight = FontWeight.SemiBold, fontSize = 11.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        TextField(
                            cwd,
                            { cwd = it },
                            singleLine = true,
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = AndyLayout.FieldHeight),
                            textStyle = LocalTextStyle.current.copy(color = TextPrimary, fontFamily = MonoFont),
                            colors = fieldColors(),
                            placeholder = { Text("blank uses project context dir", color = TextSecondary, fontFamily = MonoFont) },
                        )
                        Button(
                            onClick = {
                                val initial = cwd.ifBlank { projects.firstOrNull { it.id == selectedProjectId }?.contextDir.orEmpty() }
                                scope.launch { pickDirectory(initial.ifBlank { null })?.let { cwd = it } }
                            },
                            colors = primaryButtonColors(),
                        ) { Text("browse") }
                    }
                }
                LabeledField("Env (KEY=VALUE)", envText, { envText = it }, Modifier.fillMaxWidth(), singleLine = false, minHeight = 110.dp)
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(selectedProjectId, ProjectAction(action?.id ?: nextId, name.trim(), icon, command.trim(), cwd.trim().takeIf { it.isNotBlank() }, parseEnvLines(envText))) },
                enabled = projects.any { it.id == selectedProjectId } && name.isNotBlank() && command.isNotBlank(),
                colors = primaryButtonColors(),
            ) { Text("Save") }
        },
        dismissButton = { OutlinedButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

private fun Map<String, String>.toEnvText(): String = entries.joinToString("\n") { "${it.key}=${it.value}" }

private fun parseEnvLines(value: String): Map<String, String> = value.lines()
    .mapNotNull { line ->
        val trimmed = line.trim()
        if (trimmed.isBlank() || trimmed.startsWith("#")) return@mapNotNull null
        val index = trimmed.indexOf('=')
        if (index <= 0) null else trimmed.take(index).trim() to trimmed.drop(index + 1).trim()
    }
    .toMap()

private fun nextActionId(prefix: String, label: String, existing: Set<String>): String {
    val base = label.lowercase().replace(Regex("""[^a-z0-9]+"""), "-").trim('-').ifBlank { prefix }
    var id = "$prefix-$base"
    var index = 2
    while (id in existing) {
        id = "$prefix-$base-$index"
        index++
    }
    return id
}

@Composable
private fun RepoSourceBadge() {
    Surface(
        color = AndyColors.Neutral800,
        shape = RoundedCornerShape(AndyRadius.Control),
        border = BorderStroke(1.dp, PaneDividerTint),
    ) {
        Text(
            "from repo",
            color = TextSecondary,
            fontFamily = MonoFont,
            fontSize = 10.sp,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}
