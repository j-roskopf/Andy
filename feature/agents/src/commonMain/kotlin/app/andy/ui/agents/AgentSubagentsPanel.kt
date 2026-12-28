package app.andy.ui.agents

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.andy.currentTimeMillis
import app.andy.domain.ToolCallFileContent
import app.andy.model.AgentEvent
import app.andy.model.AgentLaneKind
import app.andy.model.AgentTask
import app.andy.model.SubagentEntry
import app.andy.model.SubagentStatus
import app.andy.model.SubagentSummary
import app.andy.service.AndyServices
import app.andy.service.OpenAgentTaskRequest
import app.andy.ui.components.ChatMarkdown
import app.andy.ui.components.IconButton
import app.andy.ui.components.LocalOpenAgentTask
import app.andy.ui.components.Lucide
import app.andy.ui.components.LucideIcon
import app.andy.ui.components.OutlinedButton
import app.andy.ui.components.PanelCard
import app.andy.ui.components.StatusDot
import app.andy.ui.components.StatusDotVariant
import app.andy.ui.components.ThinkingOrb
import app.andy.ui.components.bottomBorder
import app.andy.ui.theme.AndyColors
import app.andy.ui.theme.AndyRadius
import app.andy.ui.theme.AndySpace
import app.andy.ui.theme.Cyan
import app.andy.ui.theme.DisplayFont
import app.andy.ui.theme.Green
import app.andy.ui.theme.MonoFont
import app.andy.ui.theme.PaneDividerTint
import app.andy.ui.theme.Red
import app.andy.ui.theme.Rust
import app.andy.ui.theme.TextPrimary
import app.andy.ui.theme.TextSecondary
import app.andy.ui.theme.Yellow
import kotlinx.coroutines.delay

/**
 * Clickable summary pill shown in the chat window whenever the model has spawned subagents
 * (e.g. "3 agents · 2 running"). Clicking toggles the [SubagentsSidePane].
 */
@Composable
internal fun SubagentsTriggerBar(
    summary: SubagentSummary,
    panelOpen: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (summary.isEmpty) return
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val shape = RoundedCornerShape(AndyRadius.Interactive)
    val bg = when {
        panelOpen -> AndyColors.Neutral850
        hovered -> AndyColors.Neutral850.copy(alpha = 0.8f)
        else -> AndyColors.SurfaceRaised
    }
    val border = if (panelOpen) AndyColors.Neutral600 else PaneDividerTint

    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .clip(shape)
                .background(bg, shape)
                .border(1.dp, border, shape)
                .hoverable(interaction)
                .pointerHoverIcon(PointerIcon.Hand)
                .semantics {
                    contentDescription = if (panelOpen) {
                        "Hide ${summary.badgeLabel}"
                    } else {
                        "Show ${summary.badgeLabel}"
                    }
                    role = Role.Button
                }
                .clickable(onClick = onClick)
                .padding(horizontal = 10.dp, vertical = 6.dp)
                .testTag("chat-subagents-trigger"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            SubagentSummaryIndicator(summary)
            Text(
                text = summary.badgeLabel,
                color = TextPrimary,
                fontFamily = DisplayFont,
                fontWeight = FontWeight.Medium,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                maxLines = 1,
            )
            summary.statusHint?.let { hint ->
                Text(
                    text = "·",
                    color = AndyColors.TextTertiary,
                    fontFamily = MonoFont,
                    fontSize = 11.sp,
                )
                Text(
                    text = hint,
                    color = summaryHintColor(summary),
                    fontFamily = MonoFont,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    maxLines = 1,
                )
            }
            LucideIcon(
                path = if (panelOpen) Lucide.ChevronLeft else Lucide.ChevronRight,
                tint = TextSecondary,
                modifier = Modifier.size(13.dp),
            )
        }
    }
}

/**
 * Pinned variant used when the follow-up composer is hidden (e.g. live interactive PTY terminal).
 */
@Composable
internal fun SubagentsPinnedSection(
    summary: SubagentSummary,
    panelOpen: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (summary.isEmpty) return
    val shape = RoundedCornerShape(
        topStart = AndyRadius.Sheet,
        topEnd = AndyRadius.Sheet,
        bottomStart = 4.dp,
        bottomEnd = 4.dp,
    )
    Box(
        modifier = modifier
            .fillMaxWidth(0.96f)
            .shadow(elevation = 1.dp, shape = shape, clip = false)
            .background(AndyColors.SidebarBg, shape)
            .padding(
                start = AndySpace.Space3,
                end = AndySpace.Space3,
                top = AndySpace.Space2,
                bottom = AndySpace.Space2,
            ),
    ) {
        SubagentsTriggerBar(
            summary = summary,
            panelOpen = panelOpen,
            onClick = onClick,
        )
    }
}

/**
 * Resizable side pane showing all subagents spawned by the current chat, their live statuses,
 * and drill-in inspection (live embedded transcript for Andy child chats, or structured
 * instructions + output inspector for provider-native subagents).
 */
@Composable
internal fun SubagentsSidePane(
    summary: SubagentSummary,
    selectedSubagentId: String?,
    onSelectSubagent: (String?) -> Unit,
    onClose: () -> Unit,
    knownTasks: List<AgentTask>,
    services: AndyServices? = null,
    onCopyText: (String) -> Unit = {},
    onToolFileOpen: (ToolCallFileContent) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val selectedEntry = remember(summary.entries, summary.unpairedResults, selectedSubagentId) {
        selectedSubagentId?.let { id ->
            summary.entries.firstOrNull { it.id == id } ?: summary.unpairedResults.firstOrNull { it.id == id }
        }
    }
    val hasLiveSubagent = remember(summary.entries) {
        summary.entries.any { it.status == SubagentStatus.Running || it.status == SubagentStatus.Queued }
    }
    var nowMillis by remember { mutableStateOf(currentTimeMillis()) }
    LaunchedEffect(hasLiveSubagent) {
        if (!hasLiveSubagent) return@LaunchedEffect
        while (true) {
            nowMillis = currentTimeMillis()
            delay(1_000)
        }
    }

    PanelCard(
        modifier = modifier.fillMaxHeight().testTag("subagents-side-pane"),
        borderColor = Color.Transparent,
        contentPadding = PaddingValues(0.dp),
        verticalArrangement = Arrangement.Top,
    ) {
        if (selectedEntry == null) {
            SubagentsListView(
                summary = summary,
                nowMillis = nowMillis,
                onSelectSubagent = { onSelectSubagent(it.id) },
                onClose = onClose,
            )
        } else {
            val linkedTask = remember(selectedEntry.linkedTaskId, knownTasks) {
                selectedEntry.linkedTaskId?.let { id -> knownTasks.firstOrNull { it.id == id } }
            }
            SubagentDetailView(
                entry = selectedEntry,
                linkedTask = linkedTask,
                knownTasks = knownTasks,
                services = services,
                nowMillis = nowMillis,
                onBack = { onSelectSubagent(null) },
                onClose = onClose,
                onCopyText = onCopyText,
                onToolFileOpen = onToolFileOpen,
            )
        }
    }
}

@Composable
private fun SubagentsListView(
    summary: SubagentSummary,
    nowMillis: Long,
    onSelectSubagent: (SubagentEntry) -> Unit,
    onClose: () -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier
                .fillMaxWidth()
                .bottomBorder(PaneDividerTint)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    "Subagents",
                    color = TextPrimary,
                    fontFamily = DisplayFont,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp,
                )
                Text(
                    summary.headerSubtitle,
                    color = TextSecondary,
                    fontFamily = MonoFont,
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            OutlinedButton(onClick = onClose) { Text("Close", fontSize = 11.sp) }
        }

        if (summary.isEmpty && summary.unpairedResults.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
                Text(
                    "No subagents spawned yet",
                    color = TextSecondary,
                    fontFamily = DisplayFont,
                    fontSize = 12.sp,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().testTag("subagents-list"),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(summary.entries, key = { it.id }) { entry ->
                    SubagentListRow(
                        entry = entry,
                        nowMillis = nowMillis,
                        onClick = { onSelectSubagent(entry) },
                    )
                }
                if (summary.unpairedResults.isNotEmpty()) {
                    item(key = "unpaired-results-header") {
                        Text(
                            text = "Unmatched results",
                            color = TextSecondary,
                            fontFamily = MonoFont,
                            fontSize = 10.sp,
                            modifier = Modifier.padding(top = 6.dp, start = 2.dp),
                        )
                    }
                    items(summary.unpairedResults, key = { it.id }) { entry ->
                        SubagentListRow(
                            entry = entry,
                            nowMillis = nowMillis,
                            onClick = { onSelectSubagent(entry) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SubagentListRow(
    entry: SubagentEntry,
    nowMillis: Long,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val shape = RoundedCornerShape(AndyRadius.Interactive)
    val accentColor = remember(entry.name) { agentSpawnNameColor(entry.name) }
    val elapsed = remember(entry.startedAtMillis, entry.endedAtMillis, entry.status, nowMillis) {
        val end = if (entry.status == SubagentStatus.Running || entry.status == SubagentStatus.Queued) {
            null
        } else {
            entry.endedAtMillis
        }
        if (entry.startedAtMillis == null) null
        else if (end == null && !entry.status.isActive) null
        else formatElapsed(entry.startedAtMillis, end, nowMillis)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(
                if (hovered) AndyColors.Neutral850 else AndyColors.SurfaceRaised,
                shape,
            )
            .border(1.dp, if (hovered) AndyColors.Neutral600 else PaneDividerTint, shape)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .semantics {
                contentDescription = "${entry.name}, ${entry.status.label}"
                role = Role.Button
            }
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 9.dp)
            .testTag("subagent-row-${entry.id}"),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            SubagentStatusIndicator(entry.status)
            entry.linkedAgent?.let { kind ->
                AgentPillIcon(kind, Modifier.size(13.dp))
            } ?: Box(
                Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(accentColor),
            )
            Text(
                text = entry.name,
                color = TextPrimary,
                fontFamily = DisplayFont,
                fontWeight = FontWeight.Medium,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            SubagentStatusBadge(
                status = entry.status,
                elapsed = elapsed,
            )
            LucideIcon(
                path = Lucide.ChevronRight,
                tint = TextSecondary,
                modifier = Modifier.size(13.dp),
            )
        }

        val errorLine = entry.errorMessage
            ?.takeIf { it.isNotBlank() }
            ?.lineSequence()
            ?.firstOrNull { it.isNotBlank() }
            .orEmpty()
        val subtitle = when {
            entry.status == SubagentStatus.Failed && errorLine.isNotBlank() -> errorLine
            entry.instructionsPreview.isNotBlank() -> entry.instructionsPreview
            else -> ""
        }
        if (subtitle.isNotBlank()) {
            Text(
                text = subtitle,
                color = if (entry.status == SubagentStatus.Failed) Red.copy(alpha = 0.9f) else TextSecondary,
                fontFamily = DisplayFont,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        val metaParts = remember(entry.type, entry.modelLabel, entry.branchName, entry.linkedTaskId) {
            buildList {
                entry.type?.takeIf { it.isNotBlank() && !it.equals(entry.name, ignoreCase = true) }?.let { add(it) }
                entry.modelLabel?.let { add(it) }
                entry.branchName?.let { add(it) }
                if (entry.linkedTaskId != null) add("chat")
            }
        }
        if (metaParts.isNotEmpty()) {
            Text(
                text = metaParts.joinToString(" · "),
                color = AndyColors.TextTertiary,
                fontFamily = MonoFont,
                fontSize = 10.sp,
                lineHeight = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun SubagentDetailView(
    entry: SubagentEntry,
    linkedTask: AgentTask?,
    knownTasks: List<AgentTask>,
    services: AndyServices?,
    nowMillis: Long,
    onBack: () -> Unit,
    onClose: () -> Unit,
    onCopyText: (String) -> Unit,
    onToolFileOpen: (ToolCallFileContent) -> Unit,
) {
    val openAgentTask = LocalOpenAgentTask.current
    val elapsed = remember(entry.startedAtMillis, entry.endedAtMillis, entry.status, nowMillis) {
        val end = if (entry.status == SubagentStatus.Running || entry.status == SubagentStatus.Queued) {
            null
        } else {
            entry.endedAtMillis
        }
        if (entry.startedAtMillis == null) null
        else if (end == null && !entry.status.isActive) null
        else formatElapsed(entry.startedAtMillis, end, nowMillis)
    }

    Column(Modifier.fillMaxSize().testTag("subagent-detail-${entry.id}")) {
        // Detail header
        Row(
            Modifier
                .fillMaxWidth()
                .bottomBorder(PaneDividerTint)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            IconButton(
                onClick = onBack,
                contentDescription = "Back to subagents",
                modifier = Modifier.testTag("subagent-detail-back"),
            ) {
                LucideIcon(Lucide.ArrowLeft, TextSecondary, Modifier.size(15.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    entry.linkedAgent?.let { kind ->
                        AgentPillIcon(kind, Modifier.size(13.dp))
                    }
                    Text(
                        text = entry.name,
                        color = TextPrimary,
                        fontFamily = DisplayFont,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    SubagentStatusIndicator(entry.status)
                    Text(
                        text = buildString {
                            append(entry.status.label)
                            if (elapsed != null) append(" · $elapsed")
                            entry.type?.takeIf { it.isNotBlank() && !it.equals(entry.name, ignoreCase = true) }?.let {
                                append(" · $it")
                            }
                            entry.modelLabel?.let { append(" · $it") }
                        },
                        color = subagentStatusColor(entry.status),
                        fontFamily = MonoFont,
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (linkedTask != null) {
                OutlinedButton(
                    onClick = {
                        openAgentTask(OpenAgentTaskRequest(linkedTask.id, linkedTask.projectId))
                    },
                    modifier = Modifier.height(28.dp).testTag("subagent-open-chat"),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text("Open chat", fontSize = 11.sp)
                        LucideIcon(Lucide.SquareArrowOutUpRight, TextSecondary, Modifier.size(11.dp))
                    }
                }
            }
            OutlinedButton(
                onClick = onClose,
                modifier = Modifier.height(28.dp),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
            ) { Text("Close", fontSize = 11.sp) }
        }

        if (linkedTask != null && services != null) {
            LinkedTaskSubagentBody(
                task = linkedTask,
                services = services,
                knownTasks = knownTasks,
                onToolFileOpen = onToolFileOpen,
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
        } else {
            NativeSubagentBody(
                entry = entry,
                onCopyText = onCopyText,
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun LinkedTaskSubagentBody(
    task: AgentTask,
    services: AndyServices,
    knownTasks: List<AgentTask>,
    onToolFileOpen: (ToolCallFileContent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val events by remember(task.id) { services.agentRuns.events(task.id) }.collectAsState()
    val hasEvents = events.isNotEmpty()

    Column(modifier) {
        task.errorMessage?.takeIf { it.isNotBlank() }?.let { error ->
            Text(
                text = error,
                color = Red,
                fontFamily = MonoFont,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .bottomBorder(PaneDividerTint)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
        if (task.lane == AgentLaneKind.Acp || hasEvents) {
            AgentTranscript(
                events = events,
                isActive = task.isActive,
                showThinkingIndicator = isSessionWorking(task) || isChatLaunching(task) || isChatRelaunching(task),
                agentLabel = task.agent.cliName,
                originalPrompt = task.prompt.ifBlank { task.title },
                originalImagePaths = task.imagePaths,
                originalAttachments = task.attachments,
                originalSkills = task.skills,
                originalPromptAtMillis = task.createdAtMillis,
                restoreScrollKey = "subagent-preview-${task.id}",
                pendingContent = task.userInputRequest?.let { request ->
                    {
                        AgentUserInputCard(
                            request = request,
                            onSubmit = { answers ->
                                services.agentRuns.respondToUserInput(task.id, request.id, answers)
                            },
                        )
                    }
                },
                onToolFileOpen = onToolFileOpen,
                knownTasks = knownTasks,
                currentTaskId = task.id,
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
        } else {
            // Terminal-lane child with no ACP transcript events yet: show prompt + latest result.
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                task.userInputRequest?.let { request ->
                    AgentUserInputCard(
                        request = request,
                        onSubmit = { answers ->
                            services.agentRuns.respondToUserInput(task.id, request.id, answers)
                        },
                    )
                }
                if (task.prompt.isNotBlank()) {
                    SubagentSectionHeader(title = "Prompt")
                    SelectionContainer {
                        Text(
                            text = task.prompt,
                            color = TextPrimary,
                            fontFamily = DisplayFont,
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(AndyColors.SurfaceRaised, RoundedCornerShape(AndyRadius.Interactive))
                                .border(1.dp, PaneDividerTint, RoundedCornerShape(AndyRadius.Interactive))
                                .padding(10.dp),
                        )
                    }
                }
                task.completedResultText?.takeIf { it.isNotBlank() }?.let { result ->
                    SubagentSectionHeader(title = "Result")
                    SelectionContainer {
                        ChatMarkdown(result, lineHeight = 19.sp)
                    }
                } ?: if (task.isActive) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(top = 4.dp),
                    ) {
                        ThinkingOrb(size = 14.dp, color = Cyan)
                        Text(
                            "Running in terminal session — open chat to view live terminal output.",
                            color = TextSecondary,
                            fontFamily = DisplayFont,
                            fontSize = 12.sp,
                        )
                    }
                } else Unit
            }
        }
    }
}

@Composable
private fun NativeSubagentBody(
    entry: SubagentEntry,
    onCopyText: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var rawExpanded by remember(entry.id) { mutableStateOf(false) }

    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (entry.instructions.isNotBlank()) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SubagentSectionHeader(
                    title = "Instructions",
                    trailingAction = {
                        Text(
                            "Copy",
                            color = TextSecondary,
                            fontFamily = DisplayFont,
                            fontSize = 11.sp,
                            modifier = Modifier
                                .pointerHoverIcon(PointerIcon.Hand)
                                .clickable { onCopyText(entry.instructions) }
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                        )
                    },
                )
                SelectionContainer {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .background(AndyColors.SurfaceRaised, RoundedCornerShape(AndyRadius.Interactive))
                            .border(1.dp, PaneDividerTint, RoundedCornerShape(AndyRadius.Interactive))
                            .padding(10.dp),
                    ) {
                        ChatMarkdown(entry.instructions, lineHeight = 19.sp)
                    }
                }
            }
        }

        val failedError = entry.errorMessage?.takeIf { it.isNotBlank() }
        if (entry.status == SubagentStatus.Failed && failedError != null) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SubagentSectionHeader(title = "Error", accentColor = Red)
                SelectionContainer {
                    Text(
                        text = failedError,
                        color = Red,
                        fontFamily = MonoFont,
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Red.copy(alpha = 0.08f), RoundedCornerShape(AndyRadius.Interactive))
                            .border(1.dp, Red.copy(alpha = 0.25f), RoundedCornerShape(AndyRadius.Interactive))
                            .padding(10.dp),
                    )
                }
            }
        }

        val output = entry.output?.takeIf { it.isNotBlank() }
        if (output != null) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SubagentSectionHeader(
                    title = "Output",
                    trailingAction = {
                        Text(
                            "Copy",
                            color = TextSecondary,
                            fontFamily = DisplayFont,
                            fontSize = 11.sp,
                            modifier = Modifier
                                .pointerHoverIcon(PointerIcon.Hand)
                                .clickable { onCopyText(output) }
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                        )
                    },
                )
                SelectionContainer {
                    ChatMarkdown(output, lineHeight = 19.sp)
                }
            }
        } else if (entry.status == SubagentStatus.Running || entry.status == SubagentStatus.Queued) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .background(AndyColors.SurfaceRaised, RoundedCornerShape(AndyRadius.Interactive))
                    .border(1.dp, PaneDividerTint, RoundedCornerShape(AndyRadius.Interactive))
                    .padding(12.dp),
            ) {
                ThinkingOrb(size = 14.dp, color = Cyan)
                Text(
                    if (entry.status == SubagentStatus.Queued) "Waiting to start…" else "Subagent is working…",
                    color = TextSecondary,
                    fontFamily = DisplayFont,
                    fontSize = 12.sp,
                )
            }
        } else if (entry.status == SubagentStatus.Done) {
            Text(
                "Completed with no additional output recorded.",
                color = TextSecondary,
                fontFamily = DisplayFont,
                fontSize = 12.sp,
            )
        }

        val rawDetail = entry.rawDetail?.takeIf { raw ->
            raw.isNotBlank() && raw != entry.instructions && raw != output
        }
        if (rawDetail != null) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier
                        .pointerHoverIcon(PointerIcon.Hand)
                        .clickable { rawExpanded = !rawExpanded }
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    LucideIcon(
                        path = if (rawExpanded) Lucide.ChevronDown else Lucide.ChevronRight,
                        tint = TextSecondary,
                        modifier = Modifier.size(12.dp),
                    )
                    Text(
                        "Raw payload",
                        color = TextSecondary,
                        fontFamily = MonoFont,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
                AnimatedVisibility(
                    visible = rawExpanded,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically(),
                ) {
                    SelectionContainer {
                        Text(
                            text = rawDetail,
                            color = TextSecondary,
                            fontFamily = MonoFont,
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(AndyColors.SurfaceRaised, RoundedCornerShape(AndyRadius.Interactive))
                                .border(1.dp, PaneDividerTint, RoundedCornerShape(AndyRadius.Interactive))
                                .padding(10.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SubagentSectionHeader(
    title: String,
    accentColor: Color = TextSecondary,
    trailingAction: (@Composable () -> Unit)? = null,
) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title.uppercase(),
            color = accentColor.copy(alpha = 0.85f),
            fontFamily = MonoFont,
            fontWeight = FontWeight.SemiBold,
            fontSize = 10.sp,
            letterSpacing = 0.5.sp,
        )
        Spacer(Modifier.weight(1f))
        trailingAction?.invoke()
    }
}

@Composable
private fun SubagentSummaryIndicator(summary: SubagentSummary) {
    when {
        summary.runningCount > 0 -> ThinkingOrb(size = 12.dp, color = Cyan)
        summary.needsInputCount > 0 -> StatusDot(variant = StatusDotVariant.Warning)
        summary.failedCount > 0 -> StatusDot(variant = StatusDotVariant.Error)
        else -> StatusDot(variant = StatusDotVariant.Success)
    }
}

@Composable
private fun SubagentStatusIndicator(status: SubagentStatus) {
    when (status) {
        SubagentStatus.Running -> ThinkingOrb(size = 12.dp, color = Cyan)
        SubagentStatus.Queued -> StatusDot(variant = StatusDotVariant.Neutral)
        SubagentStatus.NeedsInput -> StatusDot(variant = StatusDotVariant.Warning)
        SubagentStatus.Done -> StatusDot(variant = StatusDotVariant.Success)
        SubagentStatus.Failed -> StatusDot(variant = StatusDotVariant.Error)
    }
}

@Composable
private fun SubagentStatusBadge(
    status: SubagentStatus,
    elapsed: String?,
) {
    val label = buildString {
        append(status.label)
        if (elapsed != null) {
            append(" · ")
            append(elapsed)
        }
    }
    Text(
        text = label,
        color = subagentStatusColor(status),
        fontFamily = MonoFont,
        fontSize = 10.sp,
        lineHeight = 14.sp,
        maxLines = 1,
    )
}

private fun subagentStatusColor(status: SubagentStatus): Color = when (status) {
    SubagentStatus.Running -> Cyan
    SubagentStatus.Queued -> TextSecondary
    SubagentStatus.NeedsInput -> Yellow
    SubagentStatus.Done -> Green
    SubagentStatus.Failed -> Red
}

private fun summaryHintColor(summary: SubagentSummary): Color = when {
    summary.needsInputCount > 0 -> Yellow
    summary.runningCount > 0 -> Cyan
    summary.failedCount > 0 -> Red
    else -> TextSecondary
}
