package app.andy.ui.actions

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import app.andy.ui.components.AndyAlertDialog
import app.andy.ui.components.AndyHorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.andy.onImageFilesDropped
import app.andy.model.ActionProject
import app.andy.model.AgentAutonomy
import app.andy.model.AgentCliStatus
import app.andy.model.AgentKind
import app.andy.model.AgentSandboxMode
import app.andy.model.AgentStatus
import app.andy.model.AgentTask
import app.andy.model.ProjectAgentProfile
import app.andy.model.ProjectBuildPairDraft
import app.andy.model.ProjectPlanSnapshot
import app.andy.model.ProjectPlanVersion
import app.andy.model.ProjectReviewFindingSeverity
import app.andy.model.ProjectReviewStatus
import app.andy.model.ProjectSpecDraft
import app.andy.model.ProjectTask
import app.andy.model.ProjectTaskKind
import app.andy.model.ProjectTaskState
import app.andy.model.ProjectVerificationStatus
import app.andy.model.ProjectWorkflowStage
import app.andy.model.ProjectWorkflowState
import app.andy.model.effectiveSandboxMode
import app.andy.model.defaultSandboxMode
import app.andy.model.toAutonomy
import app.andy.model.grillMeInstallCommand
import app.andy.model.isGrillMeSkillName
import app.andy.model.labelFor
import app.andy.model.runtimeKind
import app.andy.model.sandboxControlLabel
import app.andy.formatDecimal
import app.andy.service.AndyServices
import app.andy.ui.agents.AgentBadge
import app.andy.ui.agents.AgentProviderModelProfileControls
import app.andy.ui.agents.AgentUserInputCard
import app.andy.ui.agents.ChatAttachedImages
import app.andy.ui.agents.UnreadDot
import app.andy.ui.components.Button
import app.andy.ui.components.ChatImageAttachButton
import app.andy.ui.components.EmptyState
import app.andy.ui.components.FilterPill
import app.andy.ui.components.LabeledField
import app.andy.ui.components.MarkdownPreview
import app.andy.ui.components.dangerOutlinedButtonColors
import app.andy.ui.components.OutlinedButton
import app.andy.ui.components.PanelCard
import app.andy.ui.components.StatusTag
import app.andy.ui.components.TextField
import app.andy.ui.components.attachChatImages
import app.andy.ui.components.onChatImagePaste
import app.andy.ui.components.fieldColors
import app.andy.ui.components.primaryButtonColors
import app.andy.ui.theme.AndyColors
import app.andy.ui.theme.AndyRadius
import app.andy.ui.theme.AndySpace
import app.andy.ui.theme.PaneDividerTint
import app.andy.ui.theme.Cyan
import app.andy.ui.theme.DisplayFont
import app.andy.ui.theme.Green
import app.andy.ui.theme.MonoFont
import app.andy.ui.theme.Panel
import app.andy.ui.theme.PanelSoft
import app.andy.ui.theme.Red
import app.andy.ui.theme.Rust
import app.andy.ui.theme.TextPrimary
import app.andy.ui.theme.TextSecondary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal data class BuildEditorSeed(
    val buildTaskId: String? = null,
    val plan: ProjectPlanSnapshot? = null,
)

@Composable
internal fun ProjectWorkflowList(
    workflow: ProjectWorkflowState,
    selectedTaskId: String?,
    unreadWorkflowTaskIds: Set<String> = emptySet(),
    collapsedTaskIds: Set<String> = emptySet(),
    onCollapsedTaskIdsChange: (Set<String>) -> Unit = {},
    onSelectTask: (String) -> Unit,
    onNewSpec: () -> Unit,
    onNewBuild: () -> Unit,
    onProfiles: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val specs = workflow.tasks.filter { it.kind == ProjectTaskKind.Spec }.sortedByDescending { it.updatedAtMillis }
    val builds = workflow.tasks.filter { it.kind == ProjectTaskKind.Build }
    val standaloneBuilds = builds.filter { it.linkedSpecTaskId == null }.sortedByDescending { it.updatedAtMillis }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Column {
                Text("Task workflows", color = TextPrimary, fontFamily = DisplayFont, fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
                Text("Specs feed build + optional review + verification loops", color = TextSecondary, fontFamily = MonoFont, fontSize = 10.sp)
            }
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(onClick = onProfiles) { Text("Profiles") }
                OutlinedButton(onClick = onNewBuild) { Text("New build") }
                Button(onClick = onNewSpec, colors = primaryButtonColors()) { Text("New spec") }
            }
        }
        if (workflow.tasks.isEmpty()) {
            EmptyState("Create a spec, or start a build from an external plan")
        } else {
            LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(specs, key = { "spec-group-${it.id}" }) { spec ->
                    val childBuilds = builds.filter { it.linkedSpecTaskId == spec.id }.sortedByDescending { it.updatedAtMillis }
                    val open = spec.id !in collapsedTaskIds
                    Column(
                        Modifier.fillMaxWidth().border(1.dp, if (selectedTaskId == spec.id) AndyColors.OrangeBorder else PaneDividerTint, RoundedCornerShape(AndyRadius.Control))
                            .animateContentSize(tween(180)),
                    ) {
                        WorkflowRow(
                            task = spec,
                            selected = selectedTaskId == spec.id,
                            unread = spec.id in unreadWorkflowTaskIds,
                            depth = 0,
                            meta = spec.planVersions.lastOrNull()?.let { "plan v${it.version}" } ?: "plan not run",
                            expanded = open,
                            expandable = childBuilds.isNotEmpty(),
                            onToggle = {
                                onCollapsedTaskIdsChange(
                                    if (open) collapsedTaskIds + spec.id else collapsedTaskIds - spec.id,
                                )
                            },
                            onClick = { onSelectTask(spec.id) },
                        )
                        AnimatedVisibility(
                            visible = open,
                            enter = fadeIn(tween(140)) + expandVertically(tween(180)),
                            exit = fadeOut(tween(100)) + shrinkVertically(tween(140)),
                        ) {
                            Column {
                                childBuilds.forEach { build ->
                                    WorkflowBuildPairRows(workflow, build, selectedTaskId, unreadWorkflowTaskIds, onSelectTask)
                                }
                            }
                        }
                    }
                }
                if (standaloneBuilds.isNotEmpty()) {
                    item(key = "standalone-builds-label") {
                        Text("STANDALONE BUILDS", color = TextSecondary, fontFamily = MonoFont, fontWeight = FontWeight.Bold, fontSize = 10.sp)
                    }
                    items(standaloneBuilds, key = { "standalone-build-${it.id}" }) { build ->
                        Column(Modifier.fillMaxWidth().border(1.dp, PaneDividerTint, RoundedCornerShape(AndyRadius.Control))) {
                            WorkflowBuildPairRows(workflow, build, selectedTaskId, unreadWorkflowTaskIds, onSelectTask)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WorkflowBuildPairRows(
    workflow: ProjectWorkflowState,
    build: ProjectTask,
    selectedTaskId: String?,
    unreadWorkflowTaskIds: Set<String>,
    onSelectTask: (String) -> Unit,
) {
    val review = workflow.tasks.firstOrNull { it.id == build.linkedReviewTaskId }
    val verification = workflow.tasks.firstOrNull { it.id == build.linkedVerificationTaskId }
    WorkflowRow(
        task = build,
        selected = selectedTaskId == build.id,
        unread = build.id in unreadWorkflowTaskIds,
        depth = 1,
        meta = "${build.attempts.size} build attempt${if (build.attempts.size == 1) "" else "s"}",
        onClick = { onSelectTask(build.id) },
    )
    review?.let { item ->
        val latest = item.reviewVerdicts.lastOrNull()
        WorkflowRow(
            task = item,
            selected = selectedTaskId == item.id,
            unread = item.id in unreadWorkflowTaskIds,
            depth = 2,
            meta = when {
                item.state == ProjectTaskState.Disabled -> "disabled · ${item.attempts.size} attempt${if (item.attempts.size == 1) "" else "s"} retained"
                latest != null -> "${reviewStatusLabel(latest.status)} · ${item.attempts.size} attempt${if (item.attempts.size == 1) "" else "s"}"
                else -> "${item.attempts.size} attempt${if (item.attempts.size == 1) "" else "s"} · no verdict"
            },
            onClick = { onSelectTask(item.id) },
        )
    }
    verification?.let { verify ->
        WorkflowRow(
            task = verify,
            selected = selectedTaskId == verify.id,
            unread = verify.id in unreadWorkflowTaskIds,
            depth = 2,
            meta = verify.verdicts.lastOrNull()?.let { "${it.status.name.lowercase()} · attempt ${verify.attempts.size}/5" }
                ?: "attempt ${verify.attempts.size}/5 · no verdict",
            onClick = { onSelectTask(verify.id) },
        )
    }
}

@Composable
private fun WorkflowRow(
    task: ProjectTask,
    selected: Boolean,
    unread: Boolean = false,
    depth: Int,
    meta: String,
    expanded: Boolean = false,
    expandable: Boolean = false,
    onToggle: () -> Unit = {},
    onClick: () -> Unit,
) {
    val accent = taskAccent(task)
    Row(
        Modifier.fillMaxWidth()
            .background(if (selected) accent.copy(alpha = 0.12f) else AndyColors.Neutral900.copy(alpha = 0.68f))
            .clickable(onClick = onClick)
            .padding(start = (10 + depth * 22).dp, end = 10.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        if (expandable) {
            Text(if (expanded) "v" else ">", color = TextSecondary, fontFamily = MonoFont, modifier = Modifier.width(10.dp).clickable(onClick = onToggle))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                Text(task.kind.label.uppercase(), color = accent, fontFamily = MonoFont, fontWeight = FontWeight.Bold, fontSize = 9.sp)
                Text(task.title, color = TextPrimary, fontFamily = DisplayFont, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(meta, color = TextSecondary, fontFamily = MonoFont, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (unread && !selected) {
            UnreadDot()
        }
        StatusTag(taskStateLabel(task.state), taskStateColor(task.state))
    }
}

@Composable
internal fun ProjectWorkflowDetail(
    services: AndyServices,
    workflow: ProjectWorkflowState,
    task: ProjectTask?,
    agentTasks: List<AgentTask>,
    onNewBuildFromPlan: (ProjectPlanSnapshot) -> Unit,
    onOpenRun: (String) -> Unit,
    onOpenArtifact: ((String) -> Unit)? = null,
    onEdit: (ProjectTask) -> Unit,
    onDelete: (ProjectTask) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    if (task == null) {
        EmptyState("Select a workflow task to inspect its inputs, outputs, and attempts")
        return
    }
    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.width(4.dp).height(48.dp).background(taskAccent(task), RoundedCornerShape(2.dp)))
            Column(Modifier.weight(1f)) {
                Text(task.kind.label.uppercase(), color = taskAccent(task), fontFamily = MonoFont, fontWeight = FontWeight.Bold, fontSize = 10.sp)
                Text(task.title, color = TextPrimary, fontFamily = DisplayFont, fontWeight = FontWeight.SemiBold, fontSize = 24.sp)
                Text(profileSummary(task.profile), color = TextSecondary, fontFamily = MonoFont, fontSize = 10.sp)
            }
            StatusTag(taskStateLabel(task.state), taskStateColor(task.state))
        }
        task.lastError?.let { WorkflowNotice(it, Red) }
        val pendingUserInput = remember(task, agentTasks) {
            task.attempts.asReversed().firstNotNullOfOrNull { attempt ->
                agentTasks.firstOrNull { it.id == attempt.runId }?.userInputRequest
                    ?.let { request -> attempt.runId to request }
            }
        }
        pendingUserInput?.let { (runId, request) ->
            AgentUserInputCard(
                request = request,
                onSubmit = { answers -> services.agentRuns.respondToUserInput(runId, request.id, answers) },
            )
        }
        val pairActive = when (task.kind) {
            ProjectTaskKind.Build -> workflowPairInFlight(task, workflow, agentTasks)
            ProjectTaskKind.Review, ProjectTaskKind.Verification -> {
                val build = workflow.tasks.firstOrNull { it.id == task.linkedBuildTaskId }
                build != null && workflowPairInFlight(build, workflow, agentTasks)
            }
            ProjectTaskKind.Spec -> workflow.tasks.filter { it.linkedSpecTaskId == task.id }.any { child ->
                workflowPairInFlight(child, workflow, agentTasks)
            }
        }
        when (task.kind) {
            ProjectTaskKind.Spec -> SpecDetail(
                task = task,
                onNewBuildFromPlan = onNewBuildFromPlan,
                onPlanViewed = services.agentRuns::markRead,
                onRun = { scope.launch { services.projectWorkflows.runSpec(task.id) } },
                onRefine = { instructions -> scope.launch { services.projectWorkflows.runSpec(task.id, instructions) } },
                onEdit = { onEdit(task) },
                canEdit = !task.isActive && !pairActive,
                onOpenArtifact = onOpenArtifact,
            )
            ProjectTaskKind.Build -> BuildDetail(services, workflow, task, agentTasks, onOpenArtifact)
            ProjectTaskKind.Review -> ReviewDetail(task, agentTasks, onOpenArtifact)
            ProjectTaskKind.Verification -> VerificationDetail(task, onOpenArtifact)
        }
        if (task.instructions.isNotBlank() && task.kind == ProjectTaskKind.Spec) {
            DetailBlock("BRIEF", task.instructions)
            if (task.imagePaths.isNotEmpty()) {
                ChatAttachedImages(paths = task.imagePaths, maxWidth = 160.dp, maxHeight = 110.dp)
            }
        }
        if (task.attempts.isNotEmpty()) {
            Text("RUN ACTIVITY", color = TextSecondary, fontFamily = MonoFont, fontWeight = FontWeight.Bold, fontSize = 10.sp)
            task.attempts.sortedByDescending { it.createdAtMillis }.forEach { attempt ->
                val run = agentTasks.firstOrNull { it.id == attempt.runId }
                Row(
                    Modifier.fillMaxWidth().background(AndyColors.Neutral900, RoundedCornerShape(AndyRadius.Control)).clickable { onOpenRun(attempt.runId) }.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AgentBadge(attempt.profile.agent)
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (attempt.isRecoveryFollowUp) "recovery ${attempt.stage.name.lowercase()} attempt ${attempt.attempt}" else "${attempt.stage.name.lowercase()} attempt ${attempt.attempt}",
                            color = TextPrimary,
                            fontFamily = MonoFont,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 11.sp,
                        )
                        Text(run?.status?.name?.lowercase() ?: "run removed", color = TextSecondary, fontFamily = MonoFont, fontSize = 10.sp)
                    }
                    run?.totalCostUsd?.let { Text("$${formatDecimal(it, 3)}", color = TextSecondary, fontFamily = MonoFont, fontSize = 10.sp) }
                    Text("Open", color = Cyan, fontFamily = MonoFont, fontSize = 10.sp)
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (task.kind != ProjectTaskKind.Spec) {
                OutlinedButton(onClick = { onEdit(task) }, enabled = !task.isActive && !pairActive) { Text("Edit") }
            }
            Spacer(Modifier.weight(1f))
            OutlinedButton(onClick = { onDelete(task) }, enabled = !task.isActive && !pairActive, colors = dangerOutlinedButtonColors()) { Text("Delete") }
        }
    }
}

@Composable
private fun SpecDetail(
    task: ProjectTask,
    onNewBuildFromPlan: (ProjectPlanSnapshot) -> Unit,
    onPlanViewed: (String) -> Unit,
    onRun: () -> Unit,
    onRefine: (String) -> Unit,
    onEdit: () -> Unit,
    canEdit: Boolean,
    onOpenArtifact: ((String) -> Unit)? = null,
) {
    var selectedVersion by remember(task.id, task.planVersions.size) { mutableStateOf(task.planVersions.lastOrNull()?.version) }
    var planExpanded by remember(task.id, selectedVersion) { mutableStateOf(false) }
    var refineOpen by remember(task.id) { mutableStateOf(false) }
    var refinementInstructions by remember(task.id) { mutableStateOf("") }
    val version = task.planVersions.firstOrNull { it.version == selectedVersion } ?: task.planVersions.lastOrNull()
    version?.let { plan ->
        LaunchedEffect(plan.runId) { onPlanViewed(plan.runId) }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
            onClick = { if (task.planVersions.isEmpty()) onRun() else refineOpen = true },
            enabled = !task.isActive,
            colors = primaryButtonColors(),
        ) { Text(if (task.planVersions.isEmpty()) "Run spec" else "Refine spec") }
        OutlinedButton(onClick = onEdit, enabled = canEdit) { Text("Edit") }
        if (task.grillMeEnabled) StatusTag("grill-me", Rust)
        Spacer(Modifier.weight(1f))
        version?.let { plan ->
            OutlinedButton(onClick = {
                onNewBuildFromPlan(ProjectPlanSnapshot(plan.text, task.id, plan.version, "${task.title} · v${plan.version}"))
            }) { Text("New build from this plan") }
            if (onOpenArtifact != null) {
                OutlinedButton(onClick = {
                    onOpenArtifact(app.andy.domain.workflowCatalogId(plan.runId, "plan.md"))
                }) { Text("Open in Artifacts") }
            }
        }
    }
    if (task.planVersions.isEmpty()) {
        WorkflowNotice("No implementation plan yet. Spec runs are always fresh planning sessions.", Cyan)
    } else {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            task.planVersions.sortedByDescending { it.version }.forEach { plan ->
                FilterPill("v${plan.version}", selectedVersion == plan.version, Rust) { selectedVersion = plan.version }
            }
        }
        version?.let {
            CollapsibleDetailBlock(
                label = "IMPLEMENTATION PLAN · V${it.version}",
                value = it.text,
                expanded = planExpanded,
                onToggle = { planExpanded = !planExpanded },
                collapsedPreviewLines = 4,
            )
        }
    }
    if (refineOpen) {
        AndyAlertDialog(
            onDismissRequest = { refineOpen = false },
            containerColor = Panel,
            title = {
                Text("Refine spec", color = TextPrimary, fontFamily = DisplayFont, fontWeight = FontWeight.SemiBold)
            },
            text = {
                LabeledField(
                    "Additional refinement instructions",
                    refinementInstructions,
                    { refinementInstructions = it },
                    Modifier.width(620.dp),
                    singleLine = false,
                    minHeight = 150.dp,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onRefine(refinementInstructions.trim())
                        refinementInstructions = ""
                        refineOpen = false
                    },
                    enabled = refinementInstructions.isNotBlank(),
                    colors = primaryButtonColors(),
                ) { Text("Refine spec") }
            },
            dismissButton = {
                OutlinedButton(onClick = { refineOpen = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun BuildDetail(
    services: AndyServices,
    workflow: ProjectWorkflowState,
    build: ProjectTask,
    runs: List<AgentTask>,
    @Suppress("UNUSED_PARAMETER") onOpenArtifact: ((String) -> Unit)? = null,
) {
    val scope = rememberCoroutineScope()
    var planExpanded by remember(build.id, build.planSnapshot?.text) { mutableStateOf(false) }
    var followUpOpen by remember(build.id) { mutableStateOf(false) }
    var followUp by remember(build.id) { mutableStateOf("") }
    var followUpImagePaths by remember(build.id) { mutableStateOf<List<String>>(emptyList()) }
    var followUpImageDragActive by remember(build.id) { mutableStateOf(false) }
    var recoveryActionError by remember(build.id) { mutableStateOf<String?>(null) }
    val review = workflow.tasks.firstOrNull { it.id == build.linkedReviewTaskId }
    val verification = workflow.tasks.firstOrNull { it.id == build.linkedVerificationTaskId }
    val cost = remember(build, review, verification, runs) {
        val runIds = (build.attempts + review?.attempts.orEmpty() + verification?.attempts.orEmpty()).map { it.runId }.toSet()
        runs.filter { it.id in runIds }.sumOf { it.totalCostUsd ?: 0.0 }
    }
    val activeBuildRun = remember(build, runs) {
        build.attempts
            .filter { it.stage == ProjectWorkflowStage.Build }
            .maxByOrNull { it.createdAtMillis }
            ?.let { attempt -> runs.firstOrNull { it.id == attempt.runId } }
            ?.takeIf { it.isActive && it.workflowStage == ProjectWorkflowStage.Build }
    }
    // Waiting alone is a handoff park, not an in-flight run — do not hide follow-up/resume behind Pause/Stop.
    val pairInFlight = remember(build, review, verification, runs) {
        workflowPairInFlight(build, workflow, runs)
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        when {
            pairInFlight -> {
                activeBuildRun?.let { run ->
                    OutlinedButton(onClick = { services.agentRuns.completeWorkflowRun(run.id) }) {
                        Text("Mark build complete")
                    }
                }
                OutlinedButton(onClick = { services.projectWorkflows.pauseBuildPair(build.id) }) { Text("Pause after current") }
                OutlinedButton(onClick = { services.projectWorkflows.stopBuildPair(build.id) }, colors = dangerOutlinedButtonColors()) { Text("Stop current") }
            }
            build.recoveryMode -> {
                OutlinedButton(onClick = { followUpOpen = true }) { Text("Add build follow-up") }
                if (build.reviewEnabled && build.reviewStale) {
                    Button(onClick = {
                        scope.launch { recoveryActionError = services.projectWorkflows.startRecoveryReview(build.id) }
                    }, colors = primaryButtonColors()) { Text("Review all changes") }
                }
            }
            build.state == ProjectTaskState.Draft -> Button(onClick = { scope.launch { services.projectWorkflows.startBuildPair(build.id) } }, colors = primaryButtonColors()) { Text("Start pair") }
            build.state == ProjectTaskState.Completed -> OutlinedButton(onClick = { followUpOpen = true }) { Text("Add build follow-up") }
            build.state == ProjectTaskState.NeedsAttention || build.state == ProjectTaskState.Paused -> {
                // Attention/pause after review or verify limits: recovery follow-up is the real escape hatch.
                // Resume stays available for transient stops, but follow-up must remain visible.
                OutlinedButton(onClick = { followUpOpen = true }) { Text("Add build follow-up") }
                Button(onClick = { scope.launch { services.projectWorkflows.resumeBuildPair(build.id) } }, colors = primaryButtonColors()) { Text("Resume pair") }
            }
            else -> Button(onClick = { scope.launch { services.projectWorkflows.resumeBuildPair(build.id) } }, colors = primaryButtonColors()) { Text("Resume pair") }
        }
        Spacer(Modifier.weight(1f))
        Text(
            build.maxBudgetUsd?.let { "$${formatDecimal(cost, 3)} / $${formatDecimal(it, 2)} reported" } ?: "$${formatDecimal(cost, 3)} reported",
            color = TextSecondary, fontFamily = MonoFont, fontSize = 10.sp,
        )
    }
    CollapsibleDetailBlock(
        label = "FROZEN PLAN · ${build.planSnapshot?.sourceLabel.orEmpty()}",
        value = build.planSnapshot?.text.orEmpty(),
        expanded = planExpanded,
        onToggle = { planExpanded = !planExpanded },
    )
    if (build.buildNotes.isNotBlank()) DetailBlock("BUILD NOTES", build.buildNotes)
    if (build.recoveryMode) {
        WorkflowNotice(
            if (build.reviewStale) "Manual recovery is open. Add any tested fixes, then run one cumulative review when ready." else "Manual recovery review is current.",
            Cyan,
        )
    }
    recoveryActionError?.let { WorkflowNotice(it, Red) }
    if (build.reviewEnabled) {
        val failureCount = review?.reviewVerdicts?.count {
            it.status == ProjectReviewStatus.ChangesRequested && it.reviewGeneration == build.reviewGeneration
        } ?: 0
        DetailBlock(
            "REVIEW GATE · GENERATION ${build.reviewGeneration}",
            buildString {
                append("Enabled")
                if (build.singleReviewPass) {
                    append(" · single pass")
                } else {
                    append(" · ").append(failureCount).append('/').append(build.maxReviewFailures).append(" blocking verdicts")
                }
                build.reviewInstructions.takeIf { it.isNotBlank() }?.let { append("\n\nCustom instructions\n").append(it) }
            },
        )
    } else if (review != null) {
        DetailBlock("REVIEW GATE", "Disabled · prior review history is retained")
    }
    if (build.verificationInstructions.isNotBlank()) DetailBlock("VERIFICATION CRITERIA", build.verificationInstructions)
    build.workspacePath?.let { DetailBlock("WORKSPACE", listOfNotNull(it, build.branchName).joinToString("\n")) }
    if (followUpOpen) {
        AndyAlertDialog(
            onDismissRequest = { followUpOpen = false },
            containerColor = Panel,
            title = { Text("Add build follow-up", color = TextPrimary, fontFamily = DisplayFont, fontWeight = FontWeight.SemiBold) },
            text = {
                Column(Modifier.width(620.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        "what did testing reveal?",
                        color = TextSecondary,
                        fontFamily = MonoFont,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 11.sp,
                    )
                    TextField(
                        value = followUp,
                        onValueChange = { followUp = it },
                        singleLine = false,
                        minLines = 6,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 150.dp)
                            .onChatImagePaste(scope) { added ->
                                followUpImagePaths = attachChatImages(followUpImagePaths, added)
                            }
                            .onImageFilesDropped(
                                onFiles = { dropped -> followUpImagePaths = attachChatImages(followUpImagePaths, dropped) },
                                onDragActiveChange = { active -> followUpImageDragActive = active },
                            )
                            .border(
                                if (followUpImageDragActive) 2.dp else 1.dp,
                                if (followUpImageDragActive) Cyan else PaneDividerTint,
                                RoundedCornerShape(AndyRadius.Control),
                            ),
                        textStyle = LocalTextStyle.current.copy(color = TextPrimary, fontFamily = MonoFont),
                        colors = fieldColors(),
                        placeholder = {
                            Text(
                                if (followUpImageDragActive) "release to attach images" else "describe the issue — attach, paste, or drag screenshots",
                                color = if (followUpImageDragActive) Cyan else TextSecondary,
                                fontFamily = MonoFont,
                            )
                        },
                    )
                    if (followUpImagePaths.isNotEmpty()) {
                        ChatAttachedImages(
                            paths = followUpImagePaths,
                            onRemove = { path -> followUpImagePaths = followUpImagePaths.filterNot { it == path } },
                            maxWidth = 140.dp,
                            maxHeight = 100.dp,
                        )
                    }
                    ChatImageAttachButton(
                        onImagesAttached = { added ->
                            followUpImagePaths = attachChatImages(followUpImagePaths, added)
                        },
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        scope.launch {
                            val error = services.projectWorkflows.startRecoveryFollowUp(
                                build.id,
                                followUp.trim(),
                                followUpImagePaths,
                            )
                            recoveryActionError = error
                            if (error == null) {
                                followUp = ""
                                followUpImagePaths = emptyList()
                                followUpOpen = false
                            }
                        }
                    },
                    enabled = followUp.isNotBlank() || followUpImagePaths.isNotEmpty(),
                    colors = primaryButtonColors(),
                ) { Text("Start follow-up") }
            },
            dismissButton = { OutlinedButton(onClick = { followUpOpen = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun ReviewDetail(
    task: ProjectTask,
    runs: List<AgentTask>,
    onOpenArtifact: ((String) -> Unit)? = null,
) {
    val attemptByRunId = remember(task.attempts) { task.attempts.associateBy { it.runId } }
    val showGeneration = remember(task.reviewVerdicts) {
        task.reviewVerdicts.map { it.reviewGeneration }.distinct().size > 1
    }
    val latestRun = remember(task, runs) {
        task.attempts.maxByOrNull { it.createdAtMillis }?.runId?.let { runId -> runs.firstOrNull { it.id == runId } }
    }
    SelectionContainer {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            DetailBlock(
                "STANDARD RUBRIC",
                "Correctness · plan alignment · maintainability · security · scope",
            )
            if (task.reviewInstructions.isNotBlank()) DetailBlock("CUSTOM REVIEW INSTRUCTIONS", task.reviewInstructions)
            if (onOpenArtifact != null) {
                val runId = task.reviewVerdicts.maxByOrNull { it.createdAtMillis }?.runId
                    ?: task.attempts.maxByOrNull { it.createdAtMillis }?.runId
                if (runId != null) {
                    OutlinedButton(onClick = {
                        onOpenArtifact(app.andy.domain.workflowCatalogId(runId, "review.json"))
                    }) { Text("Open in Artifacts") }
                }
            }
            if (task.state == ProjectTaskState.Disabled) {
                WorkflowNotice("Review is disabled. Prior findings and transcripts remain available for audit.", TextSecondary)
            }
            latestRun?.completedChanges?.summary?.files?.takeIf { it.isNotEmpty() }?.let { files ->
                DetailBlock(
                    "REVIEW WORKSPACE CHANGES",
                    files.joinToString("\n") { "${it.path} (+${it.additions} -${it.deletions})" },
                )
            }
            if (task.reviewVerdicts.isEmpty()) {
                WorkflowNotice("No structured review verdict yet.", AndyColors.Blue)
            } else {
                task.reviewVerdicts.sortedByDescending { it.createdAtMillis }.forEachIndexed { index, verdict ->
                    val attempt = attemptByRunId[verdict.runId]
                    WorkflowNotice(
                        reviewVerdictHeadline(
                            statusLabel = reviewStatusLabel(verdict.status),
                            summary = verdict.summary,
                            attempt = attempt?.attempt,
                            reviewGeneration = verdict.reviewGeneration,
                            latest = index == 0,
                            showGeneration = showGeneration || verdict.reviewGeneration > 1,
                        ),
                        if (verdict.status == ProjectReviewStatus.Approved) Green else Red,
                    )
                    ProjectReviewFindingSeverity.entries.forEach { severity ->
                        verdict.findings.filter { it.severity == severity }.takeIf { it.isNotEmpty() }?.let { findings ->
                            DetailBlock(
                                severity.name.uppercase(),
                                findings.joinToString("\n\n") { finding ->
                                    buildString {
                                        append("• ").append(finding.title).append(" — ").append(finding.details)
                                        finding.file?.let { file ->
                                            append("\n  ").append(file)
                                            finding.line?.let { append(':').append(it) }
                                        }
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

internal fun reviewVerdictHeadline(
    statusLabel: String,
    summary: String,
    attempt: Int?,
    reviewGeneration: Int,
    latest: Boolean,
    showGeneration: Boolean,
): String = buildString {
    if (latest) append("Latest · ")
    append(statusLabel)
    attempt?.let { append(" · attempt ").append(it) }
    if (showGeneration) append(" · generation ").append(reviewGeneration)
    append('\n').append(summary)
}

@Composable
private fun VerificationDetail(
    task: ProjectTask,
    onOpenArtifact: ((String) -> Unit)? = null,
) {
    SelectionContainer {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (task.verificationInstructions.isNotBlank()) {
                DetailBlock("VERIFICATION INSTRUCTIONS", task.verificationInstructions)
            }
            if (onOpenArtifact != null) {
                val runId = task.verdicts.lastOrNull()?.runId
                    ?: task.attempts.maxByOrNull { it.createdAtMillis }?.runId
                if (runId != null) {
                    OutlinedButton(onClick = {
                        onOpenArtifact(app.andy.domain.workflowCatalogId(runId, "verification.json"))
                    }) { Text("Open in Artifacts") }
                }
            }
            task.verdicts.lastOrNull()?.let { verdict ->
                WorkflowNotice(verdict.summary, if (verdict.status == ProjectVerificationStatus.Passed) Green else Red)
                if (verdict.evidence.isNotEmpty()) DetailBlock("EVIDENCE", verdict.evidence.joinToString("\n") { "• $it" })
                if (verdict.failures.isNotEmpty()) DetailBlock("FAILURES", verdict.failures.joinToString("\n") { "• $it" })
            } ?: WorkflowNotice("No structured verifier verdict yet.", Cyan)
        }
    }
}

@Composable
private fun DetailBlock(label: String, value: String, selectable: Boolean = false) {
    PanelCard(
        modifier = Modifier.fillMaxWidth(),
        background = AndyColors.Neutral900,
        contentPadding = PaddingValues(AndySpace.Space4),
        verticalArrangement = Arrangement.spacedBy(AndySpace.Space2),
    ) {
        Text(label, color = TextSecondary, fontFamily = MonoFont, fontWeight = FontWeight.Bold, fontSize = 9.sp)
        if (selectable) SelectionContainer { Text(value, color = TextPrimary, fontFamily = MonoFont, fontSize = 11.sp, lineHeight = 17.sp) }
        else Text(value, color = TextPrimary, fontFamily = MonoFont, fontSize = 11.sp, lineHeight = 17.sp)
    }
}

@Composable
private fun CollapsibleDetailBlock(
    label: String,
    value: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    collapsedPreviewLines: Int = 0,
) {
    val preview = remember(value, collapsedPreviewLines) {
        if (collapsedPreviewLines <= 0) "" else collapsedPlanPreview(value, collapsedPreviewLines)
    }
    PanelCard(
        modifier = Modifier.fillMaxWidth().animateContentSize(tween(180)),
        background = AndyColors.Neutral900,
        contentPadding = PaddingValues(0.dp),
        verticalArrangement = Arrangement.Top,
    ) {
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(label, color = TextSecondary, fontFamily = MonoFont, fontWeight = FontWeight.Bold, fontSize = 9.sp, modifier = Modifier.weight(1f))
            Text(if (expanded) "v" else ">", color = TextSecondary, fontFamily = MonoFont, fontSize = 10.sp)
        }
        if (!expanded && preview.isNotBlank()) {
            Text(
                preview,
                color = TextPrimary.copy(alpha = 0.78f),
                fontFamily = MonoFont,
                fontSize = 11.sp,
                lineHeight = 17.sp,
                maxLines = collapsedPreviewLines,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggle)
                    .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
            )
        }
        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn(tween(140)) + expandVertically(tween(180)),
            exit = fadeOut(tween(100)) + shrinkVertically(tween(140)),
        ) {
            SelectionContainer {
                Text(
                    value,
                    color = TextPrimary,
                    fontFamily = MonoFont,
                    fontSize = 11.sp,
                    lineHeight = 17.sp,
                    modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                )
            }
        }
    }
}

private fun collapsedPlanPreview(value: String, maxLines: Int): String {
    val lines = value.trimEnd().lines()
    if (lines.isEmpty() || lines.all { it.isBlank() }) return ""
    val taken = lines.take(maxLines).joinToString("\n")
    return if (lines.size > maxLines) taken.trimEnd() + "…" else taken
}

@Composable
private fun WorkflowNotice(text: String, color: Color) {
    PanelCard(
        modifier = Modifier.fillMaxWidth(),
        background = color.copy(alpha = 0.09f),
        borderColor = color.copy(alpha = 0.35f),
        contentPadding = PaddingValues(AndySpace.Space3),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(AndySpace.Space3)) {
            Box(Modifier.width(3.dp).height(28.dp).background(color, RoundedCornerShape(2.dp)))
            Text(text, color = TextPrimary, fontFamily = MonoFont, fontSize = 10.sp, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
internal fun ProjectScratchpadEditor(
    services: AndyServices,
    projectId: String,
    persistedText: String,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    var text by remember(projectId) { mutableStateOf(persistedText) }
    var focused by remember(projectId) { mutableStateOf(false) }
    var previewing by remember(projectId) { mutableStateOf(persistedText.isNotBlank()) }
    LaunchedEffect(projectId, persistedText) {
        if (!focused && text != persistedText) text = persistedText
    }
    LaunchedEffect(projectId, text) {
        if (text == persistedText) return@LaunchedEffect
        delay(500)
        services.projectWorkflows.updateScratchpad(projectId, text)
    }
    DisposableEffect(projectId) {
        onDispose {
            if (text != persistedText) {
                // Composition scope is cancelled on leave; flush on an independent scope.
                CoroutineScope(Dispatchers.Default).launch {
                    services.projectWorkflows.updateScratchpad(projectId, text)
                }
            }
        }
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("Project scratchpad", color = TextPrimary, fontFamily = DisplayFont, fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
                Spacer(Modifier.weight(1f))
                Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    FilterPill("Edit", !previewing, Cyan) { previewing = false }
                    FilterPill("Preview", previewing, Rust) {
                        previewing = true
                        focused = false
                        if (text != persistedText) scope.launch { services.projectWorkflows.updateScratchpad(projectId, text) }
                    }
                }
            }
            Text("Loose context, constraints, and reminders. Tasks snapshot this only when enabled.", color = TextSecondary, fontFamily = MonoFont, fontSize = 10.sp)
        }
        if (previewing) {
            MarkdownPreview(
                text = text,
                modifier = Modifier.fillMaxSize(),
                onTextChange = { text = it },
            )
        } else {
            TextField(
                value = text,
                onValueChange = { text = it },
                singleLine = false,
                minLines = 18,
                modifier = Modifier.fillMaxSize().onFocusChanged { state ->
                    val wasFocused = focused
                    focused = state.isFocused
                    if (wasFocused && !state.isFocused && text != persistedText) {
                        scope.launch { services.projectWorkflows.updateScratchpad(projectId, text) }
                    }
                },
                placeholder = { Text("Paste notes, constraints, commands, or half-formed thinking here…", color = TextSecondary, fontFamily = MonoFont) },
            )
        }
    }
}

@Composable
internal fun SpecTaskDialog(
    services: AndyServices,
    project: ActionProject,
    workflow: ProjectWorkflowState,
    existing: ProjectTask?,
    cliStatuses: List<AgentCliStatus>,
    prefilledTitle: String = "",
    prefilledBrief: String = "",
    onDismiss: () -> Unit,
    onSaved: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val providerModels by services.agentRuns.providerModels.collectAsState()
    val localBackends by services.agentRuns.localModelBackends.collectAsState()
    val initialProfile = existing?.profile ?: workflow.profiles[ProjectTaskKind.Spec] ?: ProjectAgentProfile()
    var title by remember(existing?.id, prefilledTitle) { mutableStateOf(existing?.title ?: prefilledTitle) }
    var brief by remember(existing?.id, prefilledBrief) { mutableStateOf(existing?.instructions ?: prefilledBrief) }
    var imagePaths by remember(existing?.id) { mutableStateOf(existing?.imagePaths.orEmpty()) }
    var imageDragActive by remember(existing?.id) { mutableStateOf(false) }
    var profile by remember(existing?.id) { mutableStateOf(initialProfile) }
    var includeScratchpad by remember(existing?.id) { mutableStateOf(existing?.includeScratchpad ?: false) }
    val installedSkills by services.agentRuns.skills(profile.runtimeKind(), project.contextDir).collectAsState()
    val hasPortableGrillSkills = installedSkills.any { isGrillMeSkillName(it.name) }
    var grillMe by remember(existing?.id) { mutableStateOf(existing?.grillMeEnabled == true) }
    AndyAlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Panel,
        title = { Text(if (existing == null) "New spec" else "Edit spec", color = TextPrimary, fontFamily = DisplayFont, fontWeight = FontWeight.SemiBold) },
        text = {
            Column(Modifier.width(760.dp).heightIn(max = 690.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                LabeledField("Title", title, { title = it }, Modifier.fillMaxWidth(), testTag = "spec-title-field")
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("brief", color = TextSecondary, fontFamily = MonoFont, fontWeight = FontWeight.SemiBold, fontSize = 11.sp)
                    TextField(
                        value = brief,
                        onValueChange = { brief = it },
                        singleLine = false,
                        minLines = 6,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 170.dp)
                            .testTag("spec-brief-field")
                            .onChatImagePaste(scope) { added ->
                                imagePaths = attachChatImages(imagePaths, added)
                            }
                            .onImageFilesDropped(
                                onFiles = { dropped -> imagePaths = attachChatImages(imagePaths, dropped) },
                                onDragActiveChange = { active -> imageDragActive = active },
                            )
                            .border(
                                if (imageDragActive) 2.dp else 1.dp,
                                if (imageDragActive) Cyan else PaneDividerTint,
                                RoundedCornerShape(AndyRadius.Control),
                            ),
                        textStyle = LocalTextStyle.current.copy(color = TextPrimary, fontFamily = MonoFont),
                        colors = fieldColors(),
                        placeholder = {
                            Text(
                                if (imageDragActive) "release to attach images" else "describe the work — attach, paste, or drag images",
                                color = if (imageDragActive) Cyan else TextSecondary,
                                fontFamily = MonoFont,
                            )
                        },
                    )
                    if (imagePaths.isNotEmpty()) {
                        ChatAttachedImages(
                            paths = imagePaths,
                            onRemove = { path -> imagePaths = imagePaths.filterNot { it == path } },
                            maxWidth = 140.dp,
                            maxHeight = 100.dp,
                        )
                    }
                    ChatImageAttachButton(
                        onImagesAttached = { added -> imagePaths = attachChatImages(imagePaths, added) },
                    )
                }
                ProjectAgentProfileEditor("SPEC PROFILE", profile, { profile = it }, cliStatuses, providerModels, ProjectTaskKind.Spec, localBackends)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterPill("Include scratchpad", includeScratchpad, Cyan) { includeScratchpad = !includeScratchpad }
                        FilterPill("Use grill-me", grillMe, Rust) { grillMe = !grillMe }
                    }
                    if (!hasPortableGrillSkills) {
                        GrillMeInstallHint(
                            agent = profile.runtimeKind(),
                            onRefresh = { services.agentRuns.refreshSkills(profile.runtimeKind(), project.contextDir) },
                        )
                    }
                }
                WorkflowNotice("Spec runs in plan mode by default; change Access above for accept edits or skip permissions.", Green)
            }
        },
        confirmButton = {
            Button(onClick = {
                scope.launch {
                    val id = services.projectWorkflows.saveSpec(
                        ProjectSpecDraft(
                            projectId = project.id,
                            title = title,
                            brief = brief,
                            profile = profile,
                            includeScratchpad = includeScratchpad,
                            grillMeEnabled = grillMe,
                            taskId = existing?.id,
                            imagePaths = imagePaths,
                        ),
                    )
                    onSaved(id)
                }
            }, enabled = title.isNotBlank() && brief.isNotBlank(), colors = primaryButtonColors()) { Text("Save draft") }
        },
        dismissButton = { OutlinedButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun GrillMeInstallHint(agent: AgentKind, onRefresh: () -> Unit) {
    PanelCard(
        modifier = Modifier.fillMaxWidth(),
        background = Rust.copy(alpha = 0.09f),
        borderColor = Rust.copy(alpha = 0.35f),
        contentPadding = PaddingValues(10.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Text("Optional: install portable grill-me skills for ${agent.label}.", color = TextPrimary, fontFamily = MonoFont, fontSize = 10.sp)
        Text("Andy runs grill-me headlessly for every provider; these skills are only needed outside Andy.", color = TextSecondary, fontFamily = MonoFont, fontSize = 10.sp)
        SelectionContainer {
            Text(agent.grillMeInstallCommand(), color = TextPrimary, fontFamily = MonoFont, fontSize = 10.sp)
        }
        OutlinedButton(onClick = onRefresh, modifier = Modifier.height(28.dp)) { Text("check again", fontSize = 10.sp) }
    }
}

@Composable
internal fun BuildPairDialog(
    services: AndyServices,
    project: ActionProject,
    workflow: ProjectWorkflowState,
    seed: BuildEditorSeed,
    cliStatuses: List<AgentCliStatus>,
    onDismiss: () -> Unit,
    onSaved: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val providerModels by services.agentRuns.providerModels.collectAsState()
    val localBackends by services.agentRuns.localModelBackends.collectAsState()
    val existing = seed.buildTaskId?.let { id -> workflow.tasks.firstOrNull { it.id == id } }
    val linkedReview = existing?.linkedReviewTaskId?.let { id -> workflow.tasks.firstOrNull { it.id == id } }
    val linkedVerify = existing?.linkedVerificationTaskId?.let { id -> workflow.tasks.firstOrNull { it.id == id } }
    val availablePlans = workflow.tasks.filter { it.kind == ProjectTaskKind.Spec }.flatMap { spec ->
        spec.planVersions.map { version -> version.toSnapshot(spec) }
    }.sortedByDescending { it.sourceVersion }
    val initialPlan = seed.plan ?: existing?.planSnapshot ?: availablePlans.firstOrNull() ?: ProjectPlanSnapshot("")
    val reuseSpecTitle = existing == null && seed.plan?.sourceSpecTaskId != null
    val sourceSpecTitle = initialPlan.sourceSpecTaskId
        ?.let { sourceId -> workflow.tasks.firstOrNull { it.id == sourceId }?.title }
        .orEmpty()
    var title by remember(existing?.id, seed.plan) { mutableStateOf(existing?.title ?: sourceSpecTitle) }
    var plan by remember(existing?.id, seed.plan) { mutableStateOf(initialPlan) }
    var externalPlan by remember(existing?.id, seed.plan) { mutableStateOf(initialPlan.sourceSpecTaskId == null) }
    var planExpanded by remember(existing?.id, seed.plan) { mutableStateOf(false) }
    var buildNotes by remember(existing?.id) { mutableStateOf(existing?.buildNotes.orEmpty()) }
    var verificationInstructions by remember(existing?.id) { mutableStateOf(existing?.verificationInstructions.orEmpty()) }
    var buildProfile by remember(existing?.id) { mutableStateOf(existing?.profile ?: workflow.profiles[ProjectTaskKind.Build] ?: ProjectAgentProfile()) }
    var reviewEnabled by remember(existing?.id) { mutableStateOf(existing?.reviewEnabled ?: false) }
    var singleReviewPass by remember(existing?.id) { mutableStateOf(existing?.singleReviewPass ?: false) }
    var reviewInstructions by remember(existing?.id) { mutableStateOf(existing?.reviewInstructions.orEmpty()) }
    var reviewProfile by remember(existing?.id) { mutableStateOf(linkedReview?.profile ?: workflow.profiles[ProjectTaskKind.Review] ?: ProjectAgentProfile()) }
    var verifyProfile by remember(existing?.id) { mutableStateOf(linkedVerify?.profile ?: workflow.profiles[ProjectTaskKind.Verification] ?: ProjectAgentProfile()) }
    var includeBuildScratchpad by remember(existing?.id) { mutableStateOf(existing?.includeScratchpad ?: false) }
    var includeReviewScratchpad by remember(existing?.id) { mutableStateOf(linkedReview?.includeScratchpad ?: false) }
    var includeVerifyScratchpad by remember(existing?.id) { mutableStateOf(linkedVerify?.includeScratchpad ?: false) }
    var budgetText by remember(existing?.id) { mutableStateOf(existing?.maxBudgetUsd?.toString().orEmpty()) }
    var planMenu by remember { mutableStateOf(false) }
    AndyAlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Panel,
        title = { Text(if (existing == null) "New build" else "Edit build", color = TextPrimary, fontFamily = DisplayFont, fontWeight = FontWeight.SemiBold) },
        text = {
            Column(Modifier.width(820.dp).heightIn(max = 720.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                if (!reuseSpecTitle) LabeledField("Title", title, { title = it }, Modifier.fillMaxWidth(), testTag = "build-title-field")
                if (existing == null) {
                    if (reuseSpecTitle) {
                        CollapsibleDetailBlock(
                            label = "FROZEN WHEN SAVED · ${plan.sourceLabel}",
                            value = plan.text,
                            expanded = planExpanded,
                            onToggle = { planExpanded = !planExpanded },
                        )
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
                            FilterPill("Spec plan", !externalPlan, Cyan) {
                                if (availablePlans.isNotEmpty()) {
                                    externalPlan = false
                                    plan = availablePlans.first()
                                }
                            }
                            FilterPill("Pasted plan", externalPlan, Rust) {
                                externalPlan = true
                                plan = ProjectPlanSnapshot(plan.text.takeIf { plan.sourceSpecTaskId == null }.orEmpty())
                            }
                            if (!externalPlan) Box(Modifier.weight(1f)) {
                                OutlinedButton(
                                    onClick = { planMenu = true },
                                    modifier = Modifier.fillMaxWidth(),
                                    fixedHeight = false,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    Text(
                                        plan.sourceLabel,
                                        modifier = Modifier.fillMaxWidth(),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                DropdownMenu(expanded = planMenu, onDismissRequest = { planMenu = false }, containerColor = PanelSoft) {
                                    availablePlans.forEach { candidate -> DropdownMenuItem(text = { Text(candidate.sourceLabel, color = TextPrimary) }, onClick = { plan = candidate; planMenu = false }) }
                                }
                            }
                        }
                        if (externalPlan) {
                            LabeledField("Implementation plan", plan.text, { plan = ProjectPlanSnapshot(it) }, Modifier.fillMaxWidth(), singleLine = false, minHeight = 190.dp)
                        } else {
                            CollapsibleDetailBlock(
                                label = "FROZEN WHEN SAVED · ${plan.sourceLabel}",
                                value = plan.text,
                                expanded = planExpanded,
                                onToggle = { planExpanded = !planExpanded },
                            )
                        }
                    }
                } else {
                    CollapsibleDetailBlock(
                        label = "FROZEN PLAN · ${plan.sourceLabel}",
                        value = plan.text,
                        expanded = planExpanded,
                        onToggle = { planExpanded = !planExpanded },
                    )
                }
                LabeledField("Build notes (optional)", buildNotes, { buildNotes = it }, Modifier.fillMaxWidth(), singleLine = false, minHeight = 90.dp, testTag = "build-notes-field")
                LabeledField("Reported-cost guardrail in USD (optional)", budgetText, { budgetText = it.filter { char -> char.isDigit() || char == '.' } }, Modifier.fillMaxWidth())
                ProjectAgentProfileEditor("BUILD PROFILE", buildProfile, { buildProfile = it }, cliStatuses, providerModels, ProjectTaskKind.Build, localBackends)
                FilterPill("Build gets scratchpad snapshot", includeBuildScratchpad, Cyan) { includeBuildScratchpad = !includeBuildScratchpad }
                FilterPill("Run review before verification", reviewEnabled, AndyColors.Blue) { reviewEnabled = !reviewEnabled }
                AnimatedVisibility(reviewEnabled) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        LabeledField("Custom review instructions (optional)", reviewInstructions, { reviewInstructions = it }, Modifier.fillMaxWidth(), singleLine = false, minHeight = 100.dp)
                        ProjectAgentProfileEditor("REVIEW PROFILE · BUILD WORKSPACE INHERITED", reviewProfile, { reviewProfile = it }, cliStatuses, providerModels, ProjectTaskKind.Review, localBackends)
                        FilterPill("Reviewer gets scratchpad snapshot", includeReviewScratchpad, AndyColors.Blue) { includeReviewScratchpad = !includeReviewScratchpad }
                        FilterPill("Single review pass (no rebuild loop)", singleReviewPass, Rust) { singleReviewPass = !singleReviewPass }
                    }
                }
                LabeledField("Verification instructions (optional)", verificationInstructions, { verificationInstructions = it }, Modifier.fillMaxWidth(), singleLine = false, minHeight = 130.dp)
                AnimatedVisibility(verificationInstructions.isNotBlank()) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        ProjectAgentProfileEditor("VERIFICATION PROFILE", verifyProfile, { verifyProfile = it }, cliStatuses, providerModels, ProjectTaskKind.Verification, localBackends)
                        FilterPill("Verifier gets scratchpad snapshot", includeVerifyScratchpad, Cyan) { includeVerifyScratchpad = !includeVerifyScratchpad }
                    }
                }
                WorkflowNotice("Saving never launches a run. Review changes pause existing workflows until you explicitly resume.", Green)
            }
        },
        confirmButton = {
            Button(onClick = {
                scope.launch {
                    val id = services.projectWorkflows.saveBuildPair(
                        ProjectBuildPairDraft(
                            projectId = project.id,
                            title = title,
                            plan = plan,
                            buildNotes = buildNotes,
                            verificationInstructions = verificationInstructions,
                            buildProfile = buildProfile,
                            verificationProfile = verifyProfile,
                            includeScratchpadInBuild = includeBuildScratchpad,
                            includeScratchpadInVerification = includeVerifyScratchpad,
                            maxBudgetUsd = budgetText.toDoubleOrNull(),
                            buildTaskId = existing?.id,
                            reviewEnabled = reviewEnabled,
                            singleReviewPass = singleReviewPass,
                            reviewInstructions = reviewInstructions,
                            reviewProfile = reviewProfile,
                            includeScratchpadInReview = includeReviewScratchpad,
                        ),
                    )
                    onSaved(id)
                }
            }, enabled = title.isNotBlank() && plan.text.isNotBlank(), colors = primaryButtonColors()) { Text("Save build") }
        },
        dismissButton = { OutlinedButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
internal fun ProjectProfilesDialog(
    services: AndyServices,
    workflow: ProjectWorkflowState,
    cliStatuses: List<AgentCliStatus>,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val providerModels by services.agentRuns.providerModels.collectAsState()
    val localBackends by services.agentRuns.localModelBackends.collectAsState()
    var spec by remember(workflow.projectId) { mutableStateOf(workflow.profiles[ProjectTaskKind.Spec] ?: ProjectAgentProfile()) }
    var build by remember(workflow.projectId) { mutableStateOf(workflow.profiles[ProjectTaskKind.Build] ?: ProjectAgentProfile()) }
    var review by remember(workflow.projectId) { mutableStateOf(workflow.profiles[ProjectTaskKind.Review] ?: ProjectAgentProfile()) }
    var verify by remember(workflow.projectId) { mutableStateOf(workflow.profiles[ProjectTaskKind.Verification] ?: ProjectAgentProfile()) }
    var selectedRole by remember(workflow.projectId) { mutableStateOf(ProjectTaskKind.Spec) }
    AndyAlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Panel,
        title = { Text("Project role profiles", color = TextPrimary, fontFamily = DisplayFont, fontWeight = FontWeight.SemiBold) },
        text = {
            Column(Modifier.width(820.dp).heightIn(max = 720.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                @OptIn(ExperimentalLayoutApi::class)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ProjectTaskKind.entries.forEach { role ->
                        FilterPill(role.label.replaceFirstChar { it.uppercase() }, selectedRole == role, taskKindAccent(role)) {
                            selectedRole = role
                        }
                    }
                }
                when (selectedRole) {
                    ProjectTaskKind.Spec -> ProjectAgentProfileEditor("SPEC · PLAN BY DEFAULT", spec, { spec = it }, cliStatuses, providerModels, ProjectTaskKind.Spec, localBackends)
                    ProjectTaskKind.Build -> ProjectAgentProfileEditor("BUILD", build, { build = it }, cliStatuses, providerModels, ProjectTaskKind.Build, localBackends)
                    ProjectTaskKind.Review -> ProjectAgentProfileEditor("REVIEW · BUILD WORKSPACE INHERITED", review, { review = it }, cliStatuses, providerModels, ProjectTaskKind.Review, localBackends)
                    ProjectTaskKind.Verification -> ProjectAgentProfileEditor("VERIFY · BUILD WORKSPACE INHERITED", verify, { verify = it }, cliStatuses, providerModels, ProjectTaskKind.Verification, localBackends)
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                scope.launch {
                    services.projectWorkflows.updateProfile(workflow.projectId, ProjectTaskKind.Spec, spec)
                    services.projectWorkflows.updateProfile(workflow.projectId, ProjectTaskKind.Build, build)
                    services.projectWorkflows.updateProfile(workflow.projectId, ProjectTaskKind.Review, review)
                    services.projectWorkflows.updateProfile(workflow.projectId, ProjectTaskKind.Verification, verify)
                    onDismiss()
                }
            }, colors = primaryButtonColors()) { Text("Save profiles") }
        },
        dismissButton = { OutlinedButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
internal fun ProjectAgentProfileEditor(
    label: String,
    profile: ProjectAgentProfile,
    onChange: (ProjectAgentProfile) -> Unit,
    cliStatuses: List<AgentCliStatus>,
    providerModels: Map<AgentKind, List<app.andy.model.AgentModelOption>>,
    role: ProjectTaskKind,
    localBackends: Map<AgentKind, Boolean> = emptyMap(),
) {
    PanelCard(
        modifier = Modifier.fillMaxWidth(),
        background = AndyColors.Neutral900,
        contentPadding = PaddingValues(AndySpace.Space4),
        verticalArrangement = Arrangement.spacedBy(AndySpace.Space4),
    ) {
        Text(label, color = TextSecondary, fontFamily = MonoFont, fontWeight = FontWeight.Bold, fontSize = 10.sp)
        AgentProviderModelProfileControls(
            profile = profile,
            onChange = onChange,
            cliStatuses = cliStatuses,
            providerModels = providerModels,
            localBackends = localBackends,
            showUnavailableAsPills = true,
            showProviderIcons = false,
            showModelControls = false,
            wrapOptions = true,
        )
        ProjectProfileSection(number = "01", title = "Model") {
            AgentProviderModelProfileControls(
                profile = profile,
                onChange = onChange,
                cliStatuses = cliStatuses,
                providerModels = providerModels,
                localBackends = localBackends,
                showProviderControls = false,
                showUnavailableAsPills = true,
                showProviderIcons = false,
                showModelLabel = false,
                wrapOptions = true,
            )
        }
        ProjectProfileSection(number = "02", title = "Approvals") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FilterPill("confirm every tool call", profile.confirmToolCalls, Rust) { onChange(profile.copy(confirmToolCalls = !profile.confirmToolCalls)) }
                Text(
                    if (profile.confirmToolCalls) {
                        "Every tool call — including reads and searches — needs your OK before it runs."
                    } else {
                        "Reads and searches run without asking; writes are gated by Access below."
                    },
                    color = TextSecondary,
                    fontFamily = MonoFont,
                    fontSize = 9.sp,
                )
            }
        }
        ProjectProfileSection(number = "03", title = "Access") {
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                AgentAutonomy.entries.forEach { autonomy ->
                    FilterPill(autonomy.label, profile.autonomy == autonomy, Cyan) {
                        onChange(profile.copy(autonomy = autonomy, sandboxMode = autonomy.defaultSandboxMode()))
                    }
                }
                AgentSandboxMode.entries.forEach { mode ->
                    FilterPill(mode.labelFor(profile.runtimeKind()), profile.effectiveSandboxMode() == mode, if (mode == AgentSandboxMode.None) Rust else Cyan) {
                        onChange(profile.copy(sandboxMode = mode, autonomy = mode.toAutonomy()))
                    }
                }
            }
            if (role == ProjectTaskKind.Spec) {
                Text(
                    "Spec defaults to plan (read-only, no writes). Choose accept edits or skip permissions to let the spec agent write files or run commands without asking.",
                    color = TextSecondary,
                    fontFamily = MonoFont,
                    fontSize = 9.sp,
                )
            }
        }
        if (role != ProjectTaskKind.Spec) {
            ProjectProfileSection(number = "04", title = "Workspace") {
                @OptIn(ExperimentalLayoutApi::class)
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    if (role == ProjectTaskKind.Build) FilterPill("isolated worktree", profile.useWorktree, Rust) { onChange(profile.copy(useWorktree = !profile.useWorktree)) }
                    FilterPill("Andy MCP", profile.attachAndyMcp, Cyan) { onChange(profile.copy(attachAndyMcp = !profile.attachAndyMcp)) }
                }
            }
        }
        Text("${profile.runtimeKind().sandboxControlLabel()}: ${profile.effectiveSandboxMode().labelFor(profile.runtimeKind())}", color = TextSecondary, fontFamily = MonoFont, fontSize = 9.sp)
    }
}

@Composable
private fun ProjectProfileSection(
    number: String,
    title: String,
    content: @Composable () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(number, color = Cyan, fontFamily = MonoFont, fontWeight = FontWeight.Bold, fontSize = 9.sp)
            Spacer(Modifier.width(6.dp))
            Text(title.uppercase(), color = TextSecondary, fontFamily = MonoFont, fontWeight = FontWeight.SemiBold, fontSize = 9.sp)
            Spacer(Modifier.width(8.dp))
            AndyHorizontalDivider(modifier = Modifier.weight(1f))
        }
        content()
    }
}

private fun ProjectPlanVersion.toSnapshot(spec: ProjectTask) = ProjectPlanSnapshot(
    text = text,
    sourceSpecTaskId = spec.id,
    sourceVersion = version,
    sourceLabel = "${spec.title} · v$version",
)

private fun profileSummary(profile: ProjectAgentProfile): String = buildString {
    append(profile.agent.label)
    profile.model?.takeIf { it.isNotBlank() }?.let { append(" · ").append(it) }
    profile.reasoningEffort?.let { append(" · ").append(it.label) }
    if (profile.fastMode) append(" · fast")
}

private fun taskAccent(task: ProjectTask): Color = when (task.kind) {
    ProjectTaskKind.Spec -> Rust
    ProjectTaskKind.Build -> Cyan
    ProjectTaskKind.Review -> when (task.reviewVerdicts.lastOrNull()?.status) {
        ProjectReviewStatus.ChangesRequested -> Red
        else -> AndyColors.Blue
    }
    ProjectTaskKind.Verification -> if (task.verdicts.lastOrNull()?.status == ProjectVerificationStatus.Failed) Red else Green
}

private fun taskKindAccent(kind: ProjectTaskKind): Color = when (kind) {
    ProjectTaskKind.Spec -> Rust
    ProjectTaskKind.Build -> Cyan
    ProjectTaskKind.Review -> AndyColors.Blue
    ProjectTaskKind.Verification -> Green
}

private fun reviewStatusLabel(status: ProjectReviewStatus): String = when (status) {
    ProjectReviewStatus.Approved -> "approved"
    ProjectReviewStatus.ChangesRequested -> "changes requested"
}

/**
 * True while a build pair has an in-flight or blocked agent turn.
 * [ProjectTaskState.Waiting] alone does not count — handoffs park siblings there.
 */
private fun workflowPairInFlight(
    build: ProjectTask,
    workflow: ProjectWorkflowState,
    runs: List<AgentTask>,
): Boolean {
    val stages = listOfNotNull(
        build,
        build.linkedReviewTaskId?.let { id -> workflow.tasks.firstOrNull { it.id == id } },
        build.linkedVerificationTaskId?.let { id -> workflow.tasks.firstOrNull { it.id == id } },
    )
    if (stages.any { it.isInFlight }) return true
    return stages.any { stage ->
        val run = stage.attempts.maxByOrNull { it.createdAtMillis }?.runId
            ?.let { id -> runs.firstOrNull { it.id == id } }
            ?: return@any false
        run.isActive || run.status == AgentStatus.Blocked
    }
}

private fun taskStateLabel(state: ProjectTaskState): String = when (state) {
    ProjectTaskState.NeedsAttention -> "attention"
    else -> state.name.lowercase()
}

private fun taskStateColor(state: ProjectTaskState): Color = when (state) {
    ProjectTaskState.Completed -> Green
    ProjectTaskState.Running -> Cyan
    ProjectTaskState.Queued, ProjectTaskState.Waiting -> Rust
    ProjectTaskState.NeedsAttention, ProjectTaskState.Failed -> Red
    else -> TextSecondary
}
