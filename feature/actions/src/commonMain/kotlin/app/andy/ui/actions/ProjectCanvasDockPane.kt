package app.andy.ui.actions

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.andy.model.ActionProject
import app.andy.model.ActionsConfig
import app.andy.model.AgentTask
import app.andy.model.ProjectAction
import app.andy.model.ProjectTask
import app.andy.model.ProjectTaskKind
import app.andy.model.ProjectWorkflowState
import app.andy.model.WorkspaceState
import app.andy.service.AndyServices
import app.andy.service.OpenAgentTaskRequest
import app.andy.ui.agents.ChatTimelinePane
import app.andy.ui.artifacts.ProjectArtifactsScreen
import app.andy.ui.automations.AutomationsScreen
import app.andy.ui.components.ConfirmationDialog
import app.andy.ui.components.EmptyState
import app.andy.ui.components.LocalOpenAgentTask
import app.andy.ui.components.PaneDivider
import app.andy.ui.components.PendingConfirmation
import app.andy.ui.theme.AndyColors
import app.andy.ui.theme.AndySpace
import kotlinx.coroutines.launch

private data class DockEditingAction(val projectId: String, val action: ProjectAction?)

/**
 * Content for a project destination hosted in the shell's right dock. The chat stays on the left;
 * this pane can be resized or tabbed alongside terminals, browsers, and side chats.
 */
@Composable
fun ProjectCanvasDockPane(
    services: AndyServices,
    projectId: String,
    canvas: ProjectCanvas,
    config: ActionsConfig,
    onConfigChange: (ActionsConfig) -> Unit,
    workspaceState: WorkspaceState,
    onUpdateWorkspace: ((WorkspaceState) -> WorkspaceState) -> Unit,
    viewedAgentTaskId: String? = null,
    initialSelectionId: String? = null,
    onOpenCanvas: (projectId: String, canvas: ProjectCanvas, selectionId: String?) -> Unit = { _, _, _ -> },
    onSelectionChange: (selectionId: String?) -> Unit = {},
    onNotifyTerminalRun: (String) -> Unit = {},
    active: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val project = config.projects.firstOrNull { it.id == projectId }
    val paneModifier = modifier
        .fillMaxSize()
        // Sit on the same canvas as the chat window and dock header so the pane reads as one tile.
        .background(AndyColors.ContentBg)
        .testTag(
            when (canvas) {
                ProjectCanvas.Timeline -> "project-timeline-pane-host"
                else -> "project-task-dock"
            },
        )
    if (project == null) {
        EmptyState(
            "Project no longer exists",
            modifier = paneModifier.padding(horizontal = AndySpace.Space5, vertical = AndySpace.Space4),
        )
        return
    }
    ProjectCanvasDockContent(
        services = services,
        project = project,
        config = config,
        canvas = canvas,
        onConfigChange = onConfigChange,
        workspaceState = workspaceState,
        onUpdateWorkspace = onUpdateWorkspace,
        viewedAgentTaskId = viewedAgentTaskId,
        initialSelectionId = initialSelectionId,
        onOpenCanvas = onOpenCanvas,
        onSelectionChange = onSelectionChange,
        onNotifyTerminalRun = onNotifyTerminalRun,
        active = active,
        modifier = paneModifier,
    )
}

@Composable
private fun ProjectCanvasDockContent(
    services: AndyServices,
    project: ActionProject,
    config: ActionsConfig,
    canvas: ProjectCanvas,
    onConfigChange: (ActionsConfig) -> Unit,
    workspaceState: WorkspaceState,
    onUpdateWorkspace: ((WorkspaceState) -> WorkspaceState) -> Unit,
    viewedAgentTaskId: String?,
    initialSelectionId: String?,
    onOpenCanvas: (projectId: String, canvas: ProjectCanvas, selectionId: String?) -> Unit,
    onSelectionChange: (selectionId: String?) -> Unit,
    onNotifyTerminalRun: (String) -> Unit,
    active: Boolean,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val openAgentTask = LocalOpenAgentTask.current
    val workflowProjects by services.projectWorkflows.projects.collectAsState()
    val cliStatuses by services.agentRuns.cliStatuses.collectAsState()
    val allTasks by services.agentRuns.tasks.collectAsState()
    val loadedWorkflow = workflowProjects[project.id]
    val workflow = loadedWorkflow ?: ProjectWorkflowState(project.id)
    val projectTasks = remember(allTasks, project.id) {
        allTasks
            .filter { it.projectId == project.id && !it.archived }
            .sortedByDescending { it.createdAtMillis }
    }

    var selectedWorkflowTaskId by remember(project.id) { mutableStateOf(initialSelectionId) }
    fun selectWorkflowTask(id: String?) {
        selectedWorkflowTaskId = id
        onSelectionChange(id)
    }
    var expandedActionId by remember(project.id) { mutableStateOf<String?>(null) }
    var specEditorOpen by remember(project.id) { mutableStateOf(false) }
    var editingSpec by remember(project.id) { mutableStateOf<ProjectTask?>(null) }
    var specPrefillTitle by remember(project.id) { mutableStateOf("") }
    var specPrefillBrief by remember(project.id) { mutableStateOf("") }
    var buildEditor by remember(project.id) { mutableStateOf<BuildEditorSeed?>(null) }
    var profilesOpen by remember(project.id) { mutableStateOf(false) }
    var editingAction by remember(project.id) { mutableStateOf<DockEditingAction?>(null) }
    var pendingConfirmation by remember(project.id) { mutableStateOf<PendingConfirmation?>(null) }

    fun openChat(taskId: String) {
        openAgentTask(OpenAgentTaskRequest(taskId, project.id))
    }

    LaunchedEffect(project.id) {
        services.projectWorkflows.ensureProject(project.id)
    }
    LaunchedEffect(initialSelectionId) {
        if (initialSelectionId != null) selectedWorkflowTaskId = initialSelectionId
    }
    LaunchedEffect(loadedWorkflow?.tasks, selectedWorkflowTaskId) {
        val loaded = loadedWorkflow ?: return@LaunchedEffect
        val selected = selectedWorkflowTaskId ?: return@LaunchedEffect
        if (loaded.tasks.none { it.id == selected }) selectWorkflowTask(null)
    }

    val unreadWorkflowTaskIds = remember(projectTasks) {
        projectTasks.mapNotNullTo(mutableSetOf()) { task ->
            task.workflowTaskId?.takeIf { task.unread }
        }
    }
    if (canvas == ProjectCanvas.Tasks) {
        val unreadRunIds = remember(selectedWorkflowTaskId, workflow.tasks, projectTasks) {
            val workflowTaskId = selectedWorkflowTaskId ?: return@remember emptyList()
            val workflowTask = workflow.tasks.firstOrNull { it.id == workflowTaskId }
                ?: return@remember emptyList()
            workflowTask.attempts.mapNotNull { attempt ->
                projectTasks.firstOrNull { it.id == attempt.runId && it.unread }?.id
            }
        }
        LaunchedEffect(unreadRunIds, active) {
            if (!active) return@LaunchedEffect
            unreadRunIds.forEach { runId -> services.agentRuns.markRead(runId) }
        }
    }

    Box(
        modifier.padding(horizontal = AndySpace.Space5, vertical = AndySpace.Space4),
    ) {
        when (canvas) {
            ProjectCanvas.Chat -> EmptyState("Chat stays in the main workspace", modifier = Modifier.fillMaxSize())
            ProjectCanvas.Timeline -> {
                val selected = viewedAgentTaskId?.let { id ->
                    allTasks.firstOrNull { it.id == id && it.projectId == project.id }
                }
                ChatTimelinePane(
                    services = services,
                    task = selected,
                    workspaceState = workspaceState,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            ProjectCanvas.Tasks -> BoxWithConstraints(Modifier.fillMaxSize()) {
                val listWidth = (maxWidth * 0.42f).coerceIn(220.dp, 360.dp)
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
                        onSelectTask = { selectWorkflowTask(it) },
                        onNewSpec = {
                            editingSpec = null
                            specPrefillTitle = ""
                            specPrefillBrief = ""
                            specEditorOpen = true
                        },
                        onNewBuild = {
                            buildEditor = BuildEditorSeed()
                        },
                        onProfiles = {
                            profilesOpen = true
                        },
                        modifier = Modifier.width(listWidth).fillMaxHeight(),
                    )
                    PaneDivider(onDrag = {})
                    ProjectWorkflowDetail(
                        services = services,
                        workflow = workflow,
                        task = workflow.tasks.firstOrNull { it.id == selectedWorkflowTaskId },
                        agentTasks = projectTasks,
                        onNewBuildFromPlan = { buildEditor = BuildEditorSeed(plan = it) },
                        onOpenRun = { runId -> openChat(runId) },
                        onOpenArtifact = { artifactId ->
                            onOpenCanvas(project.id, ProjectCanvas.Artifacts, artifactId)
                        },
                        onEdit = { task ->
                            if (task.kind == ProjectTaskKind.Spec) {
                                editingSpec = task
                                specPrefillTitle = ""
                                specPrefillBrief = ""
                                specEditorOpen = true
                            } else {
                                buildEditor = BuildEditorSeed(buildTaskId = task.linkedBuildTaskId ?: task.id)
                            }
                        },
                        onDelete = { task ->
                            val hasChildren = task.kind == ProjectTaskKind.Spec &&
                                workflow.tasks.any { it.linkedSpecTaskId == task.id }
                            pendingConfirmation = PendingConfirmation(
                                title = "Delete ${task.kind.label}?",
                                message = if (hasChildren) {
                                    "This Spec has Build/Review/Verification children. Delete the entire workflow?"
                                } else {
                                    "Deletes this Build workflow and its linked Review/Verification records. Run history and worktrees remain unless removed separately."
                                },
                                confirmLabel = "Delete",
                            ) {
                                scope.launch {
                                    services.projectWorkflows.deleteTask(task.id, cascade = hasChildren)
                                    selectWorkflowTask(null)
                                }
                            }
                        },
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    )
                }
            }
            ProjectCanvas.Artifacts -> ProjectArtifactsScreen(
                services = services,
                projectId = project.id,
                projects = config.projects,
                initialSelectedId = initialSelectionId,
                onOpenChat = ::openChat,
                modifier = Modifier.fillMaxSize(),
            )
            ProjectCanvas.Automations -> AutomationsScreen(
                services = services,
                project = project,
                onOpenChat = ::openChat,
                modifier = Modifier.fillMaxSize(),
            )
            ProjectCanvas.Kanban -> KanbanBoardScreen(
                services = services,
                project = project,
                onOpenChat = ::openChat,
                onCreateSpec = { card ->
                    specPrefillTitle = card.title
                    specPrefillBrief = card.description.ifBlank { card.title }
                    editingSpec = null
                    specEditorOpen = true
                },
                modifier = Modifier.fillMaxSize(),
            )
            ProjectCanvas.Runbook -> ProjectRunbook(
                project = project,
                expandedActionId = expandedActionId,
                onExpandedActionChange = { expandedActionId = it },
                onEditAction = { editingAction = DockEditingAction(project.id, it) },
                onNewAction = { editingAction = DockEditingAction(project.id, null) },
                onRunAction = { action ->
                    onUpdateWorkspace {
                        it.copy(
                            lastActionProjectId = project.id,
                            lastActionId = action.id,
                            lastActionIdsByProject = it.lastActionIdsByProject + (project.id to action.id),
                        )
                    }
                    val runId = services.actionRuns.run(project, action)
                    onNotifyTerminalRun(runId)
                },
            )
            ProjectCanvas.Scratchpad -> ProjectScratchpadEditor(
                services = services,
                projectId = project.id,
                persistedText = workflow.scratchpad.orEmpty(),
                modifier = Modifier.fillMaxSize(),
            )
            ProjectCanvas.Worktrees -> ProjectWorktrees(
                services = services,
                project = project,
                onOpenTask = ::openChat,
                onOpenTerminalIn = { dir ->
                    onNotifyTerminalRun(services.actionRuns.openShell(project, dir))
                },
                onRunActionIn = { action, dir ->
                    onNotifyTerminalRun(services.actionRuns.run(project, action, dir))
                },
                onConfirm = { pendingConfirmation = it },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }

    if (specEditorOpen) {
        SpecTaskDialog(
            services = services,
            project = project,
            workflow = workflow,
            existing = editingSpec,
            cliStatuses = cliStatuses,
            prefilledTitle = specPrefillTitle,
            prefilledBrief = specPrefillBrief,
            onDismiss = {
                specEditorOpen = false
                editingSpec = null
                specPrefillTitle = ""
                specPrefillBrief = ""
            },
            onSaved = { id ->
                specEditorOpen = false
                editingSpec = null
                specPrefillTitle = ""
                specPrefillBrief = ""
                selectWorkflowTask(id)
                if (canvas == ProjectCanvas.Kanban) {
                    onOpenCanvas(project.id, ProjectCanvas.Tasks, id)
                }
            },
        )
    }
    buildEditor?.let { seed ->
        BuildPairDialog(
            services = services,
            project = project,
            workflow = workflow,
            seed = seed,
            cliStatuses = cliStatuses,
            onDismiss = { buildEditor = null },
        ) { id ->
            buildEditor = null
            selectWorkflowTask(id)
        }
    }
    if (profilesOpen) {
        ProjectProfilesDialog(
            services = services,
            workflow = workflow,
            cliStatuses = cliStatuses,
            onDismiss = { profilesOpen = false },
        )
    }
    editingAction?.let { edit ->
        ActionDialog(
            projects = config.projects,
            initialProjectId = edit.projectId,
            action = edit.action,
            onDismiss = { editingAction = null },
        ) { savedProjectId, action ->
            editingAction = null
            onConfigChange(
                config.copy(
                    projects = config.projects.map { item ->
                        if (item.id == savedProjectId) {
                            item.copy(
                                actions = item.actions.filterNot { it.id == action.id } + action,
                            )
                        } else {
                            item
                        }
                    },
                ),
            )
        }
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
