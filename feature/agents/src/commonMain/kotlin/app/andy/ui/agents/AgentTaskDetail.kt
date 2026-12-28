package app.andy.ui.agents

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import app.andy.ui.components.bottomBorder
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.zIndex
import app.andy.HostCodeEditor
import app.andy.rememberCopyText
import app.andy.currentTimeMillis
import app.andy.domain.ToolCallFileContent
import app.andy.domain.diffFromToolCallFileContent
import app.andy.domain.resolveWorktreeEnvironment
import app.andy.model.AgentMessageDeliveryMode
import app.andy.model.AgentKind
import app.andy.model.AgentLaneKind
import app.andy.model.AgentUserInputOrigin
import app.andy.model.AgentChangeSummary
import app.andy.model.CONNECTION_STALL_RETRY_PROMPT
import app.andy.model.IMPLEMENT_PLAN_PROMPT
import app.andy.model.AgentAttachment
import app.andy.model.AgentEvent
import app.andy.model.AgentSubagents
import app.andy.model.hasSendableAttachments
import app.andy.model.metadataLabel
import app.andy.model.turnWorkedDurationMs
import app.andy.model.AgentFileDiff
import app.andy.model.AgentThreadChangeSnapshot
import app.andy.model.AgentNativeSlashCommand
import app.andy.model.AgentNativeSlashCommands
import app.andy.model.composerSkillsForSlashMenu
import app.andy.model.mergedComposerSlashCommands
import app.andy.model.AgentSkill
import app.andy.model.HostFileSaveResult
import app.andy.model.HostSearchResult
import app.andy.model.KnownHost
import app.andy.model.filterKnownHosts
import app.andy.model.ProjectWorkflowStage
import app.andy.model.WorkspaceState
import app.andy.model.AgentTask
import app.andy.model.AgentStatus
import app.andy.model.providerAuthRecoveryOrNull
import app.andy.model.runtimeKind
import app.andy.model.composerCommandToken
import app.andy.model.modelConfigurationLabel
import app.andy.model.parseAgentGoalCommand
import app.andy.model.parseAndyLoopGoal
import app.andy.model.latestPlanHasPendingEntries
import app.andy.model.looksLikePlanMode
import app.andy.model.shouldShowConnectionStallBanner
import app.andy.onImageFilesDropped
import app.andy.readPlainText
import app.andy.service.AndyServices
import app.andy.ui.components.Button
import app.andy.ui.components.ChatComposerLayout
import app.andy.ui.components.ChatFindBar
import app.andy.ui.components.ChatMarkdown
import app.andy.ui.components.ComposerModelChip
import app.andy.ui.components.ComposerPermissionsChip
import app.andy.ui.components.ComposerProviderChip
import app.andy.ui.components.VoiceDictationButtonStyle
import app.andy.ui.components.chatComposerDrawerItemsFromPaths
import app.andy.ui.components.ChatSendButton
import app.andy.ui.components.ChatVoiceDictationButton
import app.andy.ui.components.ComposerPlaceholderHint
import app.andy.ui.components.KeyCombo
import app.andy.ui.components.LocalOnOpenFileLink
import app.andy.ui.components.onVoiceDictationShortcut
import app.andy.ui.components.rememberVoiceDictationController
import app.andy.service.OpenInvestigationRequest
import app.andy.ui.components.OutlinedButton
import app.andy.ui.components.ConfirmationDialog
import app.andy.ui.components.PendingConfirmation
import app.andy.ui.components.PanelCard
import app.andy.ui.components.PaneDivider
import app.andy.ui.components.LocalOpenInvestigation
import app.andy.ui.components.StatusDotVariant
import app.andy.ui.components.StatusTag
import app.andy.ui.components.FieldChromeStyle
import app.andy.ui.components.TextField
import app.andy.ui.components.attachChatImages
import app.andy.ui.components.attachImagesFromPicker
import app.andy.ui.components.insertTextAtCursor
import app.andy.ui.components.ChatTextAttachmentPreviewDialog
import app.andy.ui.components.onChatComposerPaste
import app.andy.ui.components.fieldColors
import app.andy.ui.components.primaryButtonColors
import app.andy.ui.theme.AndyColors
import app.andy.ui.theme.AndyLayout
import app.andy.ui.theme.AndyRadius
import app.andy.ui.theme.AndySpace
import app.andy.ui.theme.Border
import app.andy.ui.theme.Cyan
import app.andy.ui.theme.DisplayFont
import app.andy.ui.theme.Green
import app.andy.ui.theme.Yellow
import app.andy.ui.theme.MonoFont
import app.andy.ui.theme.PaneDividerTint
import app.andy.ui.theme.Red
import app.andy.ui.theme.Rust
import app.andy.ui.theme.TextPrimary
import app.andy.ui.theme.TextSecondary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private sealed class AgentToolSidePaneState {
    data class SingleFile(val diff: AgentFileDiff) : AgentToolSidePaneState()
    data class FileChangesReview(val snapshot: AgentThreadChangeSnapshot) : AgentToolSidePaneState()
    data class Subagents(val selectedId: String? = null) : AgentToolSidePaneState()
}

@Composable
fun AgentTaskDetail(
    services: AndyServices,
    task: AgentTask,
    onDelete: (AgentTask) -> Unit,
    onOpenKanbanCard: ((String) -> Unit)? = null,
    showHeader: Boolean = true,
    /**
     * When false, omit delete/details from the in-pane header (e.g. project tab-row chrome
     * owns those actions). Expanded details can still be driven via [detailsExpanded].
     */
    showDeleteDetailsActions: Boolean = true,
    /** Null keeps expansion local to the header; non-null is controlled by the caller. */
    detailsExpanded: Boolean? = null,
    onDetailsExpandedChange: ((Boolean) -> Unit)? = null,
    transcriptScrollMemory: TranscriptScrollMemory? = null,
    followUpDraftMemory: ChatFollowUpDraftMemory? = null,
    workspaceState: WorkspaceState = WorkspaceState(),
    modifier: Modifier = Modifier,
    /** False while this pane is retained but not visible (e.g. under [RetainedDestination]). */
    dictationActive: Boolean = true,
    /** Wrap the follow-up composer controls when the chat pane is too narrow for one row. */
    wrapComposerControls: Boolean = false,
) {
    val scope = rememberCoroutineScope()
    val copyText = rememberCopyText()
    val skillDirectory = task.worktreePath ?: task.cwd
    val runtimeKind = task.runtimeKind()
    val availableSkills by remember(runtimeKind, skillDirectory) {
        services.agentRuns.skills(runtimeKind, skillDirectory)
    }.collectAsState()
    val providerSlashCommands by remember(runtimeKind, skillDirectory) {
        services.agentRuns.slashCommands(runtimeKind, skillDirectory)
    }.collectAsState()
    LaunchedEffect(runtimeKind, skillDirectory) {
        services.agentRuns.refreshSlashCommands(runtimeKind, skillDirectory)
    }
    var followUpValue by remember(task.id) {
        mutableStateOf(followUpDraftMemory?.get(task.id)?.text ?: TextFieldValue(""))
    }
    var skillMenuDismissed by remember(task.id) { mutableStateOf(false) }
    var autocompleteHighlight by remember(task.id) { mutableIntStateOf(0) }
    var diffSummary by remember(task.id) { mutableStateOf<String?>(null) }
    val knownAgentTasks by services.agentRuns.tasks.collectAsState()
    // A handoff/side chat inherits the parent's worktree path as its cwd without owning it;
    // resolve that shared worktree so its Environment panel matches the parent's.
    val worktreeEnvironment = remember(
        task.id,
        task.worktreePath,
        task.cwd,
        task.branchName,
        task.originDir,
        task.parentWorktreeTaskId,
        task.projectId,
        knownAgentTasks,
    ) { resolveWorktreeEnvironment(task, knownAgentTasks) }
    var diffViewMode by remember(task.id) { mutableStateOf(DiffViewMode.Unified) }
    var toolSidePane by remember(task.id) { mutableStateOf<AgentToolSidePaneState?>(null) }
    var filePreviewPane by remember(task.id) { mutableStateOf<FileLinkPreviewState?>(null) }
    var fileLinkRequestId by remember(task.id) { mutableIntStateOf(0) }
    var toolSidePaneWidth by remember(task.id) { mutableStateOf(420f) }
    var findVisible by remember(task.id) { mutableStateOf(false) }
    var findQuery by remember(task.id) { mutableStateOf("") }
    var findMatchIndex by remember(task.id) { mutableIntStateOf(0) }
    var findMatchCount by remember(task.id) { mutableIntStateOf(0) }
    var findFocusNonce by remember(task.id) { mutableIntStateOf(0) }
    var undoError by remember(task.id) { mutableStateOf<String?>(null) }
    var pendingConfirmation by remember(task.id) { mutableStateOf<PendingConfirmation?>(null) }
    val fileLinkRoots = remember(task.worktreePath, task.cwd, task.originDir) {
        listOfNotNull(task.worktreePath, task.cwd, task.originDir).distinct()
    }
    var followUpImagePaths by remember(task.id) {
        mutableStateOf(followUpDraftMemory?.get(task.id)?.imagePaths ?: emptyList())
    }
    var followUpAttachments by remember(task.id) {
        mutableStateOf(followUpDraftMemory?.get(task.id)?.attachments ?: emptyList())
    }
    var pendingAttachmentPastes by remember(task.id) { mutableIntStateOf(0) }
    var attachmentPasteError by remember(task.id) { mutableStateOf<String?>(null) }
    var previewAttachment by remember(task.id) { mutableStateOf<AgentAttachment?>(null) }
    val followUpAttachmentDraftKey = remember(task.id) { "follow-up-${task.id}" }
    var followUpImageDragActive by remember(task.id) { mutableStateOf(false) }
    val stageFollowUpLargePaste: (String) -> Unit = { text ->
        pendingAttachmentPastes++
        attachmentPasteError = null
        scope.launch {
            val result = services.chatAttachments.stageText(
                text = text,
                draftKey = followUpAttachmentDraftKey,
            )
            pendingAttachmentPastes = (pendingAttachmentPastes - 1).coerceAtLeast(0)
            result.onSuccess { attachment ->
                followUpAttachments = followUpAttachments + attachment
            }.onFailure { error ->
                attachmentPasteError = error.message ?: "Failed to stage attachment"
            }
        }
    }
    val removeFollowUpAttachment: (AgentAttachment) -> Unit = { attachment ->
        followUpAttachments = followUpAttachments.filterNot { it.id == attachment.id }
        scope.launch { services.chatAttachments.discardStaged(attachment.id) }
    }
    LaunchedEffect(task.id, followUpValue, followUpImagePaths, followUpAttachments) {
        followUpDraftMemory?.save(
            task.id,
            ChatFollowUpDraft(followUpValue, followUpImagePaths, followUpAttachments),
        )
    }
    CollectChatComposerInbox(active = dictationActive) { item ->
        val applied = applyChatComposerAttachment(
            currentText = followUpValue,
            currentImages = followUpImagePaths,
            currentAttachments = followUpAttachments,
            item = item,
        )
        followUpValue = applied.text
        followUpImagePaths = applied.images
        followUpAttachments = applied.attachments
        applied.largeTextToStage?.let { text ->
            stageFollowUpLargePaste(text)
        }
    }
    var voiceError by remember(task.id) { mutableStateOf<String?>(null) }
    val voiceController = rememberVoiceDictationController(
        voice = services.voiceDictation,
        onText = { spoken ->
            voiceError = null
            followUpValue = insertTextAtCursor(followUpValue, spoken)
        },
        onError = { voiceError = it },
        active = dictationActive,
    )
    val voiceShortcut = remember(workspaceState.voiceDictationShortcut) { KeyCombo.decode(workspaceState.voiceDictationShortcut) }
    var scrollToLatestRequest by remember(task.id) { mutableStateOf(0) }
    var pendingSendEntranceText by remember(task.id) { mutableStateOf<String?>(null) }
    var goalEditorOpen by remember(task.id) { mutableStateOf(false) }
    var goalEditorText by remember(task.id) { mutableStateOf(task.goal.orEmpty()) }
    val hasStagedImages = followUpImagePaths.isNotEmpty()
    val hasStagedAttachments = followUpAttachments.isNotEmpty()
    LaunchedEffect(hasStagedImages, hasStagedAttachments) {
        if (hasStagedImages || hasStagedAttachments) scrollToLatestRequest++
    }
    val transcriptEvents by services.agentRuns.events(task.id).collectAsState()
    val subagentSummary = remember(transcriptEvents, knownAgentTasks, task.id) {
        AgentSubagents.collect(
            events = transcriptEvents,
            knownTasks = knownAgentTasks,
            currentTaskId = task.id,
        )
    }
    val subagentsPaneOpen = filePreviewPane == null && toolSidePane is AgentToolSidePaneState.Subagents
    LaunchedEffect(task.id, task.status, worktreeEnvironment?.ownerTaskId) {
        val ownerTaskId = worktreeEnvironment?.ownerTaskId
        if (ownerTaskId != null && !task.isActive) {
            diffSummary = services.agentRuns.worktreeDiffSummary(ownerTaskId)
        }
    }

    val supportsResume = true
    val interactiveTerminalIds by services.agentRuns.interactiveTerminalTaskIds.collectAsState()
    val contextStatus = remember(task.id, transcriptEvents, task.contextTokens, task.inputTokens, task.contextWindowTokens) {
        agentContextWindowStatus(task, transcriptEvents)
    }
    val acpSessionLive = services.agentRuns.isLaneLive(task.id)
    val acpTask = task.lane == AgentLaneKind.Acp
    val sessionsRevision by services.agentRuns.terminalSessionsRevision.collectAsState()
    // Live PTY can accept input directly — hide Andy's queue/follow-up field to avoid dual entry,
    // unless the user has staged images that should ship with the next composed message.
    // Gate on session interactivity only (not attachedTerminalIds): waiting on attach briefly
    // showed the composer and stole terminal height on resume.
    val terminalSessionActive = if (acpTask) {
        false
    } else {
        isChatTerminalInteractive(task, task.id in interactiveTerminalIds)
    }
    val sessionActive = if (acpTask) task.isActive || acpSessionLive else terminalSessionActive
    val canReconnectTerminal = !acpTask && remember(task.id, sessionsRevision, interactiveTerminalIds) {
        services.agentRuns.canReattachSession(task.id)
    }
    val showFollowUpComposer = if (acpTask) {
        supportsResume
    } else {
        supportsResume && showsChatFollowUpComposer(
            interactive = terminalSessionActive,
            hasStagedImages = followUpImagePaths.isNotEmpty(),
            canReconnect = canReconnectTerminal,
            hasStagedAttachments = hasStagedAttachments,
        )
    }
    val turnElapsedEnd = rememberElapsedEndMillis(task.id, task.finishedAtMillis, task)
    val showCompletedTurnChrome = showsCompletedTurnChrome(task)
    val workedForLabel = remember(
        transcriptEvents,
        task.startedAtMillis,
        turnElapsedEnd,
        task.status,
        showCompletedTurnChrome,
    ) {
        if (!showCompletedTurnChrome) return@remember null
        val durationMs = turnWorkedDurationMs(transcriptEvents, task.startedAtMillis, turnElapsedEnd)
            ?: return@remember null
        workedHeadline(durationMs, success = task.status != AgentStatus.Error)
    }
    val followUp = followUpValue.text
    val canSendFollowUp = followUp.isNotBlank() ||
        followUpImagePaths.isNotEmpty() ||
        hasSendableAttachments(followUpAttachments)
    val queueMode = workspaceState.agentMessageDeliveryMode == AgentMessageDeliveryMode.Queue
    val slashCommand = findActiveSlashCommand(followUp)
    val sessionCommands = remember(transcriptEvents) {
        transcriptEvents.asReversed()
            .filterIsInstance<AgentEvent.AvailableCommands>()
            .firstOrNull()
            ?.commands
            .orEmpty()
    }
    val availableCommands = remember(runtimeKind, providerSlashCommands, sessionCommands) {
        mergedComposerSlashCommands(
            agent = runtimeKind,
            providerCommands = (providerSlashCommands + sessionCommands).distinctBy {
                it.name.trim().trimStart('/', '$').lowercase()
            },
        )
    }
    val availableAcpModes = remember(transcriptEvents) {
        transcriptEvents.asReversed().filterIsInstance<AgentEvent.AvailableModes>().firstOrNull()?.modes.orEmpty()
    }
    val currentAcpModeId = remember(transcriptEvents) {
        transcriptEvents.asReversed().firstNotNullOfOrNull { event ->
            when (event) {
                is AgentEvent.ModeChanged -> event.modeId
                is AgentEvent.AvailableModes -> event.currentModeId
                else -> null
            }
        }
    }
    var modeMenuExpanded by remember(task.id) { mutableStateOf(false) }
    var permissionsMenuExpanded by remember(task.id) { mutableStateOf(false) }
    val currentAcpMode = remember(availableAcpModes, currentAcpModeId) {
        availableAcpModes.firstOrNull { it.id == currentAcpModeId } ?: availableAcpModes.firstOrNull()
    }
    val acpPlanModeActive = currentAcpMode?.looksLikePlanMode() == true
    val planModeActive = task.planMode || acpPlanModeActive
    val hasPendingPlanEntries = remember(transcriptEvents) {
        latestPlanHasPendingEntries(transcriptEvents)
    }
    val awaitingPlanConfirmation = isAwaitingPlanConfirmation(
        task = task,
        planModeActive = planModeActive,
        hasPendingPlanEntries = hasPendingPlanEntries,
    )
    val slashMenuSkills = remember(availableSkills, availableCommands) {
        composerSkillsForSlashMenu(availableSkills, availableCommands)
    }
    val matchingCommands = slashCommand?.let { command ->
        availableCommands.filter { nativeCommand ->
            nativeCommand.name.contains(command.query, ignoreCase = true) ||
                nativeCommand.description.contains(command.query, ignoreCase = true)
        }
    }.orEmpty()
    val matchingSkills = slashCommand?.let { command ->
        slashMenuSkills.filter { skill ->
            skill.name.contains(command.query, ignoreCase = true) ||
                skill.description.contains(command.query, ignoreCase = true)
        }.take(8)
    }.orEmpty()
    val slashMenuOpen = slashCommand != null && !skillMenuDismissed
    val slashMenuCount = matchingCommands.size + matchingSkills.size
    val orchestrationPrefs = remember(slashMenuOpen) {
        services.orchestrationPreferences.load()
    }
    val fileMention = if (slashCommand == null && services.capabilities.hostAutomation) {
        findComposerFileMention(followUp)
    } else {
        null
    }
    val mentionResults = composerFileMentionResults(
        query = fileMention?.query,
        hostFiles = services.hostFiles,
        roots = listOfNotNull(skillDirectory),
    )
    val mentionMenuOpen = fileMention != null && !skillMenuDismissed
    val hostMention = if (slashCommand == null && fileMention == null) {
        findComposerHostMention(followUp)
    } else {
        null
    }
    val knownHosts = composerKnownHosts(
        agentRuns = services.agentRuns,
        active = hostMention != null,
    )
    val matchingHosts = remember(hostMention?.query, knownHosts) {
        hostMention?.let { filterKnownHosts(knownHosts, it.query) }.orEmpty()
    }
    val hostMenuOpen = hostMention != null && !skillMenuDismissed
    LaunchedEffect(
        slashCommand?.query,
        slashMenuCount,
        fileMention?.query,
        mentionResults.size,
        hostMention?.query,
        matchingHosts.size,
    ) {
        autocompleteHighlight = 0
    }
    val selectedSkills = remember(followUp, availableSkills) {
        availableSkills.filter { skill -> followUp.referencesSkill(skill) }
    }
    val recovery = task.connectionRecovery
    val showConnectionStallBanner = remember(transcriptEvents, task.isActive, recovery) {
        recovery == null && shouldShowConnectionStallBanner(transcriptEvents, task.isActive)
    }
    val slashHighlight = rememberComposerSlashHighlight(
        agent = runtimeKind,
        availableSkills = availableSkills,
        availableCommands = availableCommands,
        knownHosts = knownHosts,
    )

    fun selectSkill(skill: AgentSkill) {
        val command = findActiveSlashCommand(followUp) ?: return
        val insertion = "/${skill.name} "
        followUpValue = TextFieldValue(
            text = followUp.replaceRange(command.start, command.end, insertion),
            selection = TextRange(command.start + insertion.length),
        )
        skillMenuDismissed = true
    }

    fun selectCommand(command: AgentNativeSlashCommand) {
        val slash = findActiveSlashCommand(followUp) ?: return
        val insertion = "${command.name.composerCommandToken()} "
        followUpValue = TextFieldValue(
            text = followUp.replaceRange(slash.start, slash.end, insertion),
            selection = TextRange(slash.start + insertion.length),
        )
        skillMenuDismissed = true
    }

    fun selectFileMention(result: HostSearchResult) {
        val mention = fileMention ?: return
        followUpValue = insertFileMention(followUp, mention, result)
        skillMenuDismissed = true
    }

    fun selectHostMention(host: KnownHost) {
        val mention = hostMention ?: return
        followUpValue = insertHostMention(followUp, mention, host)
        skillMenuDismissed = true
    }

    fun selectSlashAt(index: Int) {
        val commandCount = matchingCommands.size
        if (index < commandCount) {
            selectCommand(matchingCommands[index])
        } else {
            matchingSkills.getOrNull(index - commandCount)?.let(::selectSkill)
        }
    }

    fun selectMentionAt(index: Int) {
        mentionResults.getOrNull(index)?.let(::selectFileMention)
    }

    fun selectHostAt(index: Int) {
        matchingHosts.getOrNull(index)?.let(::selectHostMention)
    }

    fun submitFollowUp() {
        if (!supportsResume || !canSendFollowUp) return
        val willQueue = task.isActive || (queueMode && task.queuedFollowUps.isNotEmpty())
        val imagesSnapshot = followUpImagePaths
        val attachmentsSnapshot = followUpAttachments
        val skillsSnapshot = selectedSkills

        val goalCommand = if (AgentNativeSlashCommands.supportsGoal(task.agent)) followUp.parseAgentGoalCommand() else null
        val loopGoal = followUp.parseAndyLoopGoal()
        val sentText: String
        val skillsForSend: List<AgentSkill>
        when {
            goalCommand != null -> {
                services.agentRuns.updateGoal(task.id, goalCommand.goal)
                val remainder = goalCommand.remainingPrompt
                if (remainder.isBlank()) {
                    followUpValue = TextFieldValue("")
                    followUpImagePaths = emptyList()
                    followUpAttachments = emptyList()
                    attachmentPasteError = null
                    return
                }
                sentText = remainder
                skillsForSend = skillsSnapshot.filter { remainder.referencesSkill(it) }
            }
            else -> {
                val trimmed = followUp.trim()
                if (loopGoal != null) {
                    services.agentRuns.updateGoal(task.id, loopGoal)
                }
                sentText = trimmed
                skillsForSend = skillsSnapshot
            }
        }

        scope.launch {
            val result = if (willQueue) {
                services.agentRuns.queueFollowUpPrepared(
                    task.id,
                    sentText,
                    imagesSnapshot,
                    skillsForSend,
                    attachments = attachmentsSnapshot,
                )
            } else {
                services.agentRuns.resumePrepared(
                    task.id,
                    sentText,
                    imagesSnapshot,
                    skillsForSend,
                    attachments = attachmentsSnapshot,
                )
            }
            if (result.isFailure) {
                attachmentPasteError = result.exceptionOrNull()?.message
                    ?: "Failed to prepare text attachment"
                return@launch
            }
            // Resume appends the user row synchronously after materialize — pass the text so
            // the transcript can animate that row. Queued sends never hit the transcript, so
            // skip entrance there.
            pendingSendEntranceText = sentText.takeUnless { willQueue || it.isBlank() }
            followUpValue = TextFieldValue("")
            followUpImagePaths = emptyList()
            followUpAttachments = emptyList()
            attachmentPasteError = null
            scrollToLatestRequest++
        }
    }

    LaunchedEffect(task.goal) {
        goalEditorText = task.goal.orEmpty()
        if (task.goal == null) goalEditorOpen = false
    }

    /** Runs [action] immediately, or asks before discarding unsaved edits in the file preview pane. */
    fun withPreviewDraftGuard(action: () -> Unit) {
        val preview = filePreviewPane
        if (preview == null || preview.draft == null || preview.draft == preview.document?.content) {
            action()
            return
        }
        pendingConfirmation = PendingConfirmation(
            title = "Discard unsaved changes?",
            message = "Switching side panes will discard your unsaved edits to ${preview.requestedPath.substringAfterLast('/').substringAfterLast('\\')}.",
            confirmLabel = "Discard",
        ) {
            filePreviewPane = null
            action()
        }
    }

    fun openToolFile(content: ToolCallFileContent) {
        withPreviewDraftGuard {
            filePreviewPane = null
            toolSidePane = AgentToolSidePaneState.SingleFile(diffFromToolCallFileContent(content))
        }
    }

    fun openFileChangesReview(change: AgentEvent.FileChanges) {
        withPreviewDraftGuard {
            filePreviewPane = null
            toolSidePane = AgentToolSidePaneState.FileChangesReview(change.snapshot)
        }
    }

    fun toggleSubagentsPane() {
        if (filePreviewPane == null && toolSidePane is AgentToolSidePaneState.Subagents) {
            toolSidePane = null
            return
        }
        withPreviewDraftGuard {
            filePreviewPane = null
            toolSidePane = AgentToolSidePaneState.Subagents(selectedId = null)
        }
    }

    fun openSubagent(subagentId: String) {
        withPreviewDraftGuard {
            filePreviewPane = null
            toolSidePane = AgentToolSidePaneState.Subagents(selectedId = subagentId)
        }
    }

    fun requestUndoFileChanges(change: AgentEvent.FileChanges) {
        val fileCount = change.snapshot.summary.files.size
        pendingConfirmation = PendingConfirmation(
            title = "Undo these changes?",
            message = "This will revert $fileCount ${if (fileCount == 1) "file" else "files"} to their state before this edit.",
            confirmLabel = "Undo",
        ) {
            scope.launch {
                undoError = null
                val result = if (change.batchId.startsWith("synthetic-")) {
                    services.agentRuns.undoChangeSnapshot(task.id, change.snapshot)
                } else {
                    services.agentRuns.undoFileChanges(
                        task.id,
                        change.batchId,
                        change.groupedBatchIds,
                    )
                }
                if (!result.isSuccess) {
                    undoError = result.stderr.ifBlank { "Undo failed" }
                }
            }
        }
    }

    /**
     * Handles a markdown link click that isn't a real web URL: opens renderable text/code files
     * in Andy's code viewer and reveals non-text files or directories in the platform Finder/Explorer.
     */
    fun openFileLink(uri: String, title: String = "Code"): Boolean {
        val requestId = ++fileLinkRequestId
        scope.launch {
            val resolution = resolveFileLink(services.hostFiles, fileLinkRoots, uri, title)
            if (requestId != fileLinkRequestId) return@launch
            when (resolution) {
                is FileLinkResolution.OpenInViewer -> {
                    filePreviewPane = resolution.state
                }
                is FileLinkResolution.RevealExternally -> {
                    val result = services.hostFiles.revealInFileManager(resolution.path)
                    if (requestId == fileLinkRequestId && !result.isSuccess) {
                        filePreviewPane = FileLinkPreviewState(
                            requestedPath = resolution.path,
                            loading = false,
                            error = result.stderr.ifBlank { "Could not reveal \"${resolution.path}\" in file manager." },
                            title = title,
                        )
                    }
                }
                is FileLinkResolution.Error -> {
                    filePreviewPane = resolution.state
                }
            }
        }
        return true
    }

    fun openSkill(skill: AgentSkill) {
        val path = skill.path.trim()
        if (path.isBlank()) return
        openFileLink(path, title = "Skill")
    }

    fun saveFilePreview(path: String, text: String) {
        val current = filePreviewPane ?: return
        scope.launch {
            when (val result = services.hostFiles.save(path, text, current.document?.modifiedMillis ?: 0L)) {
                is HostFileSaveResult.Saved -> {
                    filePreviewPane = current.copy(
                        document = current.document?.copy(content = text, modifiedMillis = result.modifiedMillis),
                        draft = null,
                        error = null,
                    )
                }
                is HostFileSaveResult.Conflict -> {
                    // Keep the draft and error visible so the user's edits survive and a save can be retried.
                    filePreviewPane = current.copy(error = "Changed on disk since it was opened — not saved.")
                }
                is HostFileSaveResult.Failed -> {
                    filePreviewPane = current.copy(error = result.message)
                }
            }
        }
    }

    ProvideOnOpenFileLink(handler = { uri -> openFileLink(uri) }) {
    pendingConfirmation?.let { confirmation ->
        ConfirmationDialog(confirmation, { pendingConfirmation = null }) {
            pendingConfirmation = null
            confirmation.onConfirm()
        }
    }
    LaunchedEffect(findQuery) {
        findMatchIndex = 0
    }
    LaunchedEffect(findMatchCount) {
        if (findMatchCount == 0) {
            findMatchIndex = 0
        } else {
            findMatchIndex = findMatchIndex.coerceIn(0, findMatchCount - 1)
        }
    }
    val chatFocusRequester = remember(task.id) { FocusRequester() }
    // Selecting a chat often leaves focus on the inbox list. Claim it here so shortcuts
    // work without first clicking the composer.
    LaunchedEffect(task.id, acpTask) {
        if (!acpTask) return@LaunchedEffect
        withFrameMillis { }
        runCatching { chatFocusRequester.requestFocus() }
    }
    fun openChatFind() {
        findVisible = true
        findFocusNonce++
    }
    fun closeChatFind() {
        findVisible = false
        findQuery = ""
        findMatchIndex = 0
        findMatchCount = 0
        // Return keyboard focus to the chat pane so Cmd/Ctrl+F keeps working.
        runCatching { chatFocusRequester.requestFocus() }
    }
    fun findNext() {
        if (findMatchCount <= 0) return
        findMatchIndex = (findMatchIndex + 1) % findMatchCount
    }
    fun findPrevious() {
        if (findMatchCount <= 0) return
        findMatchIndex = (findMatchIndex - 1 + findMatchCount) % findMatchCount
    }
    Column(
        modifier
            .fillMaxSize()
            .then(
                if (acpTask && filePreviewPane == null) {
                    Modifier
                        .focusRequester(chatFocusRequester)
                        .focusable()
                        .onPreviewKeyEvent { event ->
                            if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            val primary = event.isMetaPressed || event.isCtrlPressed
                            when {
                                primary && event.key == Key.F -> {
                                    openChatFind()
                                    true
                                }
                                findVisible && event.key == Key.Escape -> {
                                    closeChatFind()
                                    true
                                }
                                findVisible && primary && !event.isShiftPressed && event.key == Key.G -> {
                                    findNext()
                                    true
                                }
                                findVisible && primary && event.isShiftPressed && event.key == Key.G -> {
                                    findPrevious()
                                    true
                                }
                                else -> false
                            }
                        }
                } else {
                    Modifier
                },
            ),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val authRecovery = remember(task.errorMessage, task.agent) { task.providerAuthRecoveryOrNull() }
        task.errorMessage?.let { error ->
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(error, color = app.andy.ui.theme.Red, fontFamily = MonoFont, fontSize = 11.sp, lineHeight = 15.sp)
                authRecovery?.let { recovery ->
                    Text(
                        recovery.instructions,
                        color = TextSecondary,
                        fontFamily = MonoFont,
                        fontSize = 10.sp,
                        lineHeight = 14.sp,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(AndySpace.Space2)) {
                        AgentHeaderAction("open login", Cyan) {
                            copyText(recovery.command)
                            scope.launch { services.agentRuns.openProviderLogin(task.agent) }
                        }
                        AgentHeaderAction("copy command", TextSecondary) {
                            copyText(recovery.command)
                        }
                    }
                }
            }
        }
        undoError?.let { error ->
            Text(error, color = app.andy.ui.theme.Red, fontFamily = MonoFont, fontSize = 11.sp, lineHeight = 15.sp)
        }
        // Only guess at an app restart when we have no concrete provider error to show.
        if (task.status == AgentStatus.Error && task.errorMessage.isNullOrBlank()) {
            Text(
                "interrupted by an app restart — retry for a fresh run, or continue interactively to pick the session back up",
                color = TextSecondary,
                fontFamily = MonoFont,
                fontSize = 11.sp,
            )
        }
        if (showHeader) {
            AgentTaskHeader(
                task = task,
                terminalLive = sessionActive,
                showDeleteDetailsActions = showDeleteDetailsActions,
                detailsExpanded = detailsExpanded,
                onDetailsExpandedChange = onDetailsExpandedChange,
                onCompleteBuild = if (task.workflowStage == ProjectWorkflowStage.Build && task.isActive) {
                    { services.agentRuns.completeWorkflowRun(task.id) }
                } else {
                    null
                },
                onRetry = { scope.launch { services.agentRuns.retry(task.id) } },
                onSignIn = authRecovery?.let { recovery ->
                    {
                        copyText(recovery.command)
                        scope.launch { services.agentRuns.openProviderLogin(task.agent) }
                    }
                },
                onDelete = { onDelete(task) },
                onKeep = if (task.temporary) {
                    { scope.launch { services.agentRuns.keepTemporaryChat(task.id) } }
                } else {
                    null
                },
                onCopyPrompt = { copyText(task.prompt) },
            )
        }
        val provenance = task.provenance
        if (provenance?.investigationId != null) {
            val openInvestigation = LocalOpenInvestigation.current
            val investigationId = provenance.investigationId!!
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "launched from ${provenance.sourceKind.name} · investigation $investigationId",
                    color = TextSecondary,
                    fontFamily = MonoFont,
                    fontSize = 11.sp,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                OutlinedButton(
                    onClick = {
                        openInvestigation(
                            OpenInvestigationRequest(
                                investigationId = investigationId,
                                eventId = provenance.eventId,
                                playbackMillis = provenance.playbackMillis,
                            ),
                        )
                    },
                    modifier = Modifier.height(28.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                ) { Text("open investigation", fontSize = 10.sp) }
            }
        }
        provenance?.kanbanCardId?.let { cardId ->
            val openKanbanCard = onOpenKanbanCard ?: return@let
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "started from a kanban card",
                    color = TextSecondary,
                    fontFamily = MonoFont,
                    fontSize = 11.sp,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                OutlinedButton(
                    onClick = { openKanbanCard(cardId) },
                    modifier = Modifier.height(28.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                ) { Text("open kanban", fontSize = 10.sp) }
            }
        }
        task.userInputRequest?.let { request ->
            if (!acpTask) {
                AgentUserInputCard(
                    request = request,
                    onSubmit = { answers -> services.agentRuns.respondToUserInput(task.id, request.id, answers) },
                    modifier = Modifier.heightIn(max = 320.dp),
                )
            }
        }
        var chatPaneWidth by remember(task.id) { mutableStateOf(0.dp) }
        val density = LocalDensity.current
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .heightIn(
                    min = when {
                        hasStagedImages || hasStagedAttachments -> 120.dp
                        else -> 280.dp
                    },
                )
                .clipToBounds()
                .then(
                    if (acpTask && filePreviewPane == null) {
                        // Transcript clicks often don't move keyboard focus (list/sidebar keeps
                        // it). Pull focus into this chat so Cmd/Ctrl+F is heard.
                        Modifier.pointerInput(task.id) {
                            awaitPointerEventScope {
                                while (true) {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    if (event.type == PointerEventType.Press) {
                                        chatFocusRequester.requestFocus()
                                    }
                                }
                            }
                        }
                    } else {
                        Modifier
                    },
                ),
        ) {
            val terminalModifier = remember { Modifier.fillMaxSize() }
            val imagesStagedLatest = rememberUpdatedState(
                newValue = { staged: List<String> ->
                    followUpImagePaths = attachChatImages(followUpImagePaths, staged)
                },
            )
            val onImagesStaged = remember<(List<String>) -> Unit>(task.id) {
                { staged -> imagesStagedLatest.value(staged) }
            }
            val pendingPermissionId = task.userInputRequest
                ?.takeIf { it.origin == AgentUserInputOrigin.AcpPermission }
                ?.id
            Row(Modifier.fillMaxSize()) {
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .onSizeChanged { size ->
                            chatPaneWidth = with(density) { size.width.toDp() }
                        },
                ) {
                    if (acpTask) {
                        AgentTranscript(
                            events = transcriptEvents,
                            isActive = task.isActive,
                            showThinkingIndicator = isSessionWorking(task) || isChatLaunching(task) || isChatRelaunching(task),
                            awaitingPlanConfirmation = awaitingPlanConfirmation,
                            agentLabel = task.agent.cliName,
                            originalPrompt = task.prompt.ifBlank { task.title },
                            originalImagePaths = task.imagePaths,
                            originalAttachments = task.attachments,
                            originalSkills = task.skills,
                            originalPromptAtMillis = task.createdAtMillis,
                            restoreScrollKey = task.id,
                            scrollMemory = transcriptScrollMemory,
                            scrollToLatestRequest = scrollToLatestRequest,
                            pendingSendEntranceText = pendingSendEntranceText,
                            onPendingSendEntranceConsumed = { pendingSendEntranceText = null },
                            autoExpandThinkingSections = workspaceState.agentTranscriptAutoExpandThinking,
                            autoExpandToolSections = workspaceState.agentTranscriptAutoExpandTools,
                            collapseActivityBetweenMessages = workspaceState.agentTranscriptCollapseActivityBlocks,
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
                            activePermissionRequestId = pendingPermissionId,
                            onToolFileOpen = ::openToolFile,
                            onSkillOpen = ::openSkill,
                            knownHostTokens = remember(knownHosts, task.hostHints) {
                                buildSet {
                                    knownHosts.forEach { host ->
                                        add(host.token)
                                        add(host.sshTarget)
                                    }
                                    task.hostHints.forEach { host ->
                                        add(host.token)
                                        add(host.sshTarget)
                                    }
                                }
                            },
                            onFileChangesReview = ::openFileChangesReview,
                            onFileChangesUndo = ::requestUndoFileChanges,
                            knownTasks = knownAgentTasks,
                            currentTaskId = task.id,
                            onOpenSubagent = ::openSubagent,
                            findQuery = if (findVisible) findQuery else "",
                            activeFindMatchIndex = findMatchIndex,
                            onFindMatchesChanged = { count -> findMatchCount = count },
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        AgentTerminalSurface(
                            services = services,
                            taskId = task.id,
                            sessionActive = terminalSessionActive,
                            onImagesStaged = onImagesStaged,
                            maskBottomChrome = showCompletedTurnChrome && !terminalSessionActive,
                            modifier = terminalModifier,
                        )
                    }
                    // Floating chips: top-right over the chat/terminal pane (Computer Use + Environment).
                    val computerUseHud by services.computerUse.hud.collectAsState()
                    val environmentWorktree = worktreeEnvironment?.takeIf { !terminalSessionActive }
                    if (computerUseHud != null || environmentWorktree != null) {
                        Column(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(top = AndySpace.Space2, end = AndySpace.Space2)
                                .zIndex(2f),
                            verticalArrangement = Arrangement.spacedBy(AndySpace.Space2),
                            horizontalAlignment = Alignment.End,
                        ) {
                            computerUseHud?.let { hud ->
                                ComputerUseChatPanel(
                                    services = services,
                                    state = hud,
                                    paneWidth = chatPaneWidth,
                                    contentFullBleed = !acpTask,
                                    onStop = { services.computerUse.panic("hud stop") },
                                )
                            }
                            if (environmentWorktree != null) {
                                WorktreeEnvironmentPanel(
                                    services = services,
                                    task = task,
                                    worktree = environmentWorktree,
                                    diffSummary = diffSummary,
                                    onDiffSummaryChange = { diffSummary = it },
                                    onCopyText = copyText,
                                    paneWidth = chatPaneWidth,
                                    contentFullBleed = !acpTask,
                                )
                            }
                        }
                    }
                    if (acpTask && findVisible) {
                        ChatFindBar(
                            query = findQuery,
                            onQueryChange = { findQuery = it },
                            matchIndex = findMatchIndex,
                            matchCount = findMatchCount,
                            onFindNext = { findNext() },
                            onFindPrevious = { findPrevious() },
                            onClose = { closeChatFind() },
                            focusNonce = findFocusNonce,
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .fillMaxWidth()
                                .padding(horizontal = AndySpace.Space3, vertical = AndySpace.Space2)
                                .zIndex(3f),
                        )
                    }
                }
                if (filePreviewPane != null || toolSidePane != null) {
                    PaneDivider(
                        onDrag = { dragX ->
                            toolSidePaneWidth = (toolSidePaneWidth - dragX).coerceIn(280f, 900f)
                        },
                    )
                }
                filePreviewPane?.let { preview ->
                    FileLinkPreviewPane(
                        state = preview,
                        onTextChange = { _, text -> filePreviewPane = filePreviewPane?.copy(draft = text) },
                        onSave = ::saveFilePreview,
                        onClose = { filePreviewPane = null },
                        modifier = Modifier.width(toolSidePaneWidth.dp).fillMaxHeight(),
                    )
                } ?: when (val pane = toolSidePane) {
                    is AgentToolSidePaneState.SingleFile -> AgentToolDiffSidePane(
                        diff = pane.diff,
                        viewMode = diffViewMode,
                        onViewModeChange = { diffViewMode = it },
                        onClose = { toolSidePane = null },
                        modifier = Modifier.width(toolSidePaneWidth.dp).fillMaxHeight(),
                    )
                    is AgentToolSidePaneState.FileChangesReview -> AgentChangesReviewSidePane(
                        snapshot = pane.snapshot,
                        viewMode = diffViewMode,
                        onViewModeChange = { diffViewMode = it },
                        onClose = { toolSidePane = null },
                        modifier = Modifier.width(toolSidePaneWidth.dp).fillMaxHeight(),
                    )
                    is AgentToolSidePaneState.Subagents -> SubagentsSidePane(
                        summary = subagentSummary,
                        selectedSubagentId = pane.selectedId,
                        onSelectSubagent = { selectedId ->
                            toolSidePane = AgentToolSidePaneState.Subagents(selectedId = selectedId)
                        },
                        onClose = { toolSidePane = null },
                        knownTasks = knownAgentTasks,
                        services = services,
                        onCopyText = copyText,
                        onToolFileOpen = ::openToolFile,
                        modifier = Modifier.width(toolSidePaneWidth.dp).fillMaxHeight(),
                    )
                    null -> Unit
                }
            }
        }
        if (!acpTask && showCompletedTurnChrome) {
            workedForLabel?.let { headline ->
                Text(headline, color = TextSecondary, fontFamily = MonoFont, fontSize = 12.sp)
            }
        }

        if (task.queuedFollowUps.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .padding(horizontal = 20.dp)
                    .widthIn(max = AndyLayout.ChatContentMaxWidth)
                    .fillMaxWidth()
                    .padding(bottom = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "${task.queuedFollowUps.size} queued message${if (task.queuedFollowUps.size == 1) "" else "s"}",
                        color = TextSecondary,
                        fontFamily = MonoFont,
                        fontSize = 11.sp,
                    )
                    if (!task.isActive) {
                        Text(
                            "Send queued",
                            color = Green,
                            fontSize = 11.sp,
                            modifier = Modifier
                                .pointerHoverIcon(PointerIcon.Hand)
                                .clickable { services.agentRuns.sendNextQueuedFollowUp(task.id) }
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                        )
                    }
                }
                task.queuedFollowUps.forEachIndexed { index, queuedFollowUp ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("${index + 1}.", color = TextSecondary, fontFamily = MonoFont, fontSize = 11.sp)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                queuedFollowUp.text.ifBlank { "images attached" },
                                color = TextPrimary,
                                fontSize = 12.sp,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (queuedFollowUp.skills.isNotEmpty()) {
                                Text(
                                    queuedFollowUp.skills.joinToString("  ") { "/${it.name}" },
                                    color = Cyan.copy(alpha = 0.85f),
                                    fontFamily = MonoFont,
                                    fontSize = 10.sp,
                                )
                            }
                        }
                        if (!task.isActive) {
                            Text(
                                "Send now",
                                color = Green,
                                fontSize = 11.sp,
                                modifier = Modifier
                                    .pointerHoverIcon(PointerIcon.Hand)
                                    .clickable { services.agentRuns.sendQueuedFollowUp(task.id, index) }
                                    .padding(horizontal = 4.dp, vertical = 2.dp),
                            )
                        }
                        Text(
                            "Remove",
                            color = TextSecondary,
                            fontSize = 11.sp,
                            modifier = Modifier
                                .pointerHoverIcon(PointerIcon.Hand)
                                .clickable { services.agentRuns.removeQueuedFollowUp(task.id, index) }
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                        )
                    }
                }
            }
        }

        if (recovery != null) {
            ConnectionRecoveryStatus(
                recovery = recovery,
                onResumeNow = if (recovery.paused) {
                    {
                        scope.launch {
                            services.agentRuns.resume(
                                taskId = task.id,
                                followUp = CONNECTION_STALL_RETRY_PROMPT,
                            )
                        }
                    }
                } else {
                    null
                },
            )
        } else if (showConnectionStallBanner) {
            ConnectionStallBanner(
                onRetry = {
                    scope.launch {
                        services.agentRuns.resume(
                            taskId = task.id,
                            followUp = CONNECTION_STALL_RETRY_PROMPT,
                        )
                    }
                },
            )
        }
        if (awaitingPlanConfirmation && showFollowUpComposer) {
            key(task.id) {
                PlanApprovalCard(
                    showImplementAction = task.workflowStage != ProjectWorkflowStage.Spec,
                    onImplement = {
                        services.agentRuns.updatePlanMode(task.id, false)
                        services.agentRuns.resume(task.id, IMPLEMENT_PLAN_PROMPT)
                    },
                    onRefine = { feedback ->
                        if (task.isActive) {
                            services.agentRuns.queueFollowUp(task.id, feedback)
                        } else {
                            services.agentRuns.resume(task.id, feedback)
                        }
                    },
                )
            }
        }

        val pinnedGoal = task.goal?.takeIf { task.userInputRequest == null }
        // When the composer is hidden (live terminal), keep the goal / subagents strips on their own.
        // When the composer is shown, they live in ChatComposerLayout.contextBar so they sit
        // flush against the input frame with no Column spacing gap.
        if (subagentSummary.isNotEmpty && !showFollowUpComposer) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                SubagentsPinnedSection(
                    summary = subagentSummary,
                    panelOpen = subagentsPaneOpen,
                    onClick = ::toggleSubagentsPane,
                )
            }
        }
        if (pinnedGoal != null && !showFollowUpComposer) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                GoalPursuitPinnedSection(
                    task = task,
                    goal = pinnedGoal,
                    editorOpen = goalEditorOpen,
                    editorText = goalEditorText,
                    onEditorOpenChange = { goalEditorOpen = it },
                    onEditorTextChange = { goalEditorText = it },
                    onSaveGoal = { services.agentRuns.updateGoal(task.id, it) },
                    onClearGoal = {
                        services.agentRuns.updateGoal(task.id, null)
                        goalEditorOpen = false
                    },
                    onPause = {
                        scope.launch(Dispatchers.Default) { services.agentRuns.stop(task.id) }
                    },
                    onResume = { prompt ->
                        services.agentRuns.resume(task.id, prompt)
                    },
                )
            }
        }

        if (showFollowUpComposer) {
            val followUpDrawerItems = if (task.userInputRequest == null) {
                chatComposerDrawerItemsFromPaths(
                    skillLabels = selectedSkills.map { skill ->
                        "/${skill.name}" to {
                            followUpValue = TextFieldValue(followUp.removeSelectedSkill(skill))
                        }
                    },
                    imagePaths = followUpImagePaths,
                    onRemoveImage = { path -> followUpImagePaths = followUpImagePaths.filterNot { it == path } },
                    attachments = followUpAttachments,
                    onRemoveAttachment = removeFollowUpAttachment,
                    onPreviewAttachment = { previewAttachment = it },
                    pendingAttachmentLabels = List(pendingAttachmentPastes) { index ->
                        "pasted.txt" to {
                            if (index == 0 && pendingAttachmentPastes > 0) {
                                pendingAttachmentPastes = (pendingAttachmentPastes - 1).coerceAtLeast(0)
                            }
                        }
                    },
                    attachmentErrors = attachmentPasteError?.let { error ->
                        listOf("pasted.txt" to error)
                    }.orEmpty(),
                )
            } else {
                emptyList()
            }
            val clipboard = LocalClipboard.current
            val followUpModelLabel = task.model?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "Auto"
            ChatComposerLayout(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 20.dp)
                    .widthIn(max = AndyLayout.ChatContentMaxWidth)
                    .fillMaxWidth()
                    .onVoiceDictationShortcut(voiceShortcut, voiceController)
                    .then(
                        if (task.userInputRequest == null) {
                            Modifier.onImageFilesDropped(
                                onFiles = { dropped ->
                                    followUpImagePaths = attachChatImages(followUpImagePaths, dropped)
                                },
                                onDragActiveChange = { active -> followUpImageDragActive = active },
                            )
                        } else {
                            Modifier
                        },
                    ),
                highlighted = followUpImageDragActive,
                drawerItems = followUpDrawerItems,
                wrapBottomControls = wrapComposerControls,
                contextBar = if (pinnedGoal != null || subagentSummary.isNotEmpty) {
                    {
                        Column(
                            Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(AndySpace.Space2),
                        ) {
                            if (subagentSummary.isNotEmpty) {
                                SubagentsTriggerBar(
                                    summary = subagentSummary,
                                    panelOpen = subagentsPaneOpen,
                                    onClick = ::toggleSubagentsPane,
                                )
                            }
                            pinnedGoal?.let { goalText ->
                                GoalPursuitBar(
                                    task = task,
                                    goal = goalText,
                                    editorOpen = goalEditorOpen,
                                    editorText = goalEditorText,
                                    onEditorOpenChange = { goalEditorOpen = it },
                                    onEditorTextChange = { goalEditorText = it },
                                    onSaveGoal = { services.agentRuns.updateGoal(task.id, it) },
                                    onClearGoal = {
                                        services.agentRuns.updateGoal(task.id, null)
                                        goalEditorOpen = false
                                    },
                                    onPause = {
                                        scope.launch(Dispatchers.Default) { services.agentRuns.stop(task.id) }
                                    },
                                    onResume = { prompt ->
                                        services.agentRuns.resume(task.id, prompt)
                                    },
                                )
                            }
                        }
                    }
                } else {
                    null
                },
                contextFraction = contextStatus?.fraction,
                contextTooltip = contextStatus?.let { agentContextUsageSummary(it) },
                onMentionClick = if (task.userInputRequest == null) {
                    {
                        followUpValue = insertTextAtCursor(followUpValue, "@")
                        skillMenuDismissed = false
                    }
                } else {
                    null
                },
                onAttachClick = if (task.userInputRequest == null) {
                    {
                        scope.launch {
                            attachImagesFromPicker { added ->
                                followUpImagePaths = attachChatImages(followUpImagePaths, added)
                            }
                        }
                    }
                } else {
                    null
                },
                input = {
                if (task.userInputRequest == null) {
                    Box(Modifier.fillMaxWidth()) {
                        var followUpLayout by remember { mutableStateOf<TextLayoutResult?>(null) }
                        TextField(
                            followUpValue,
                            {
                                followUpValue = it
                                skillMenuDismissed = false
                            },
                            singleLine = false,
                            minLines = 2,
                            maxLines = 7,
                            modifier = Modifier.fillMaxWidth()
                                .heightIn(min = 56.dp, max = 180.dp)
                                .composerOpenLinks(followUpValue.text, followUpLayout)
                                .onVoiceDictationShortcut(voiceShortcut, voiceController)
                                .onPreviewKeyEvent { event ->
                                    if (
                                        handleComposerAutocompleteKey(
                                            event = event,
                                            slashOpen = slashMenuOpen,
                                            slashCount = slashMenuCount,
                                            mentionOpen = mentionMenuOpen,
                                            mentionCount = mentionResults.size,
                                            hostOpen = hostMenuOpen,
                                            hostCount = matchingHosts.size,
                                            highlight = autocompleteHighlight,
                                            onHighlightChange = { autocompleteHighlight = it },
                                            onSelectSlash = ::selectSlashAt,
                                            onSelectMention = ::selectMentionAt,
                                            onSelectHost = ::selectHostAt,
                                            onDismiss = { skillMenuDismissed = true },
                                        )
                                    ) {
                                        return@onPreviewKeyEvent true
                                    }
                                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                    if (event.key != Key.Enter && event.key != Key.NumPadEnter) return@onPreviewKeyEvent false
                                    if (event.isShiftPressed) return@onPreviewKeyEvent false
                                    if (canSendFollowUp) submitFollowUp()
                                    true
                                }
                                .onChatComposerPaste(
                                    scope = scope,
                                    readClipboardText = { clipboard.readPlainText() },
                                    onImagesAttached = { added ->
                                        followUpImagePaths = attachChatImages(followUpImagePaths, added)
                                    },
                                    onSmallTextPaste = { pasted ->
                                        followUpValue = insertTextAtCursor(followUpValue, pasted)
                                        skillMenuDismissed = false
                                    },
                                    onLargeTextPaste = stageFollowUpLargePaste,
                                ),
                            textStyle = LocalTextStyle.current.copy(
                                color = TextPrimary,
                                fontFamily = DisplayFont,
                                fontSize = 14.sp,
                                lineHeight = 20.sp,
                            ),
                            colors = fieldColors(),
                            chromeStyle = FieldChromeStyle.Borderless,
                            visualTransformation = slashHighlight,
                            onTextLayout = { followUpLayout = it },
                            placeholder = {
                                ComposerPlaceholderHint(
                                    text = when {
                                        followUpImageDragActive -> "Release to attach images"
                                        followUpImagePaths.isNotEmpty() || followUpAttachments.isNotEmpty() ->
                                            "Add a message, or send the attachments"
                                        awaitingPlanConfirmation -> "Refine the plan, or implement above"
                                        else -> "Ask anything..."
                                    },
                                    highlighted = followUpImageDragActive,
                                )
                            },
                        )
                        DropdownMenu(
                            expanded = slashMenuOpen,
                            onDismissRequest = { skillMenuDismissed = true },
                            modifier = Modifier.widthIn(min = 300.dp, max = 460.dp),
                            properties = PopupProperties(focusable = false),
                        ) {
                            Text(
                                if (matchingCommands.isEmpty() && matchingSkills.isEmpty()) {
                                    "no ${task.agent.label} commands or skills matching /${slashCommand?.query.orEmpty()}"
                                } else {
                                    "${task.agent.label} commands and skills matching /${slashCommand?.query.orEmpty()}"
                                },
                                color = TextSecondary,
                                fontFamily = MonoFont,
                                fontSize = 10.sp,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                            )
                            matchingCommands.forEachIndexed { index, command ->
                                ComposerAutocompleteMenuItem(
                                    selected = index == autocompleteHighlight,
                                    onClick = { selectCommand(command) },
                                ) {
                                    ComposerSlashEntryMenuContent(
                                        token = command.name.composerCommandToken(),
                                        tokenColor = Green,
                                        description = command.description,
                                        orchestrationPrefs = orchestrationPrefs,
                                    )
                                }
                            }
                            matchingSkills.forEachIndexed { skillIndex, skill ->
                                val index = matchingCommands.size + skillIndex
                                ComposerAutocompleteMenuItem(
                                    selected = index == autocompleteHighlight,
                                    onClick = { selectSkill(skill) },
                                ) {
                                    ComposerSlashEntryMenuContent(
                                        token = "/${skill.name}",
                                        tokenColor = Cyan,
                                        description = skill.description,
                                        orchestrationPrefs = orchestrationPrefs,
                                    )
                                }
                            }
                        }
                        DropdownMenu(
                            expanded = mentionMenuOpen,
                            onDismissRequest = { skillMenuDismissed = true },
                            modifier = Modifier.widthIn(min = 300.dp, max = 460.dp),
                            properties = PopupProperties(focusable = false),
                        ) {
                            Text(
                                if (mentionResults.isEmpty()) {
                                    "no files matching @${fileMention?.query.orEmpty()}"
                                } else {
                                    "files matching @${fileMention?.query.orEmpty()}"
                                },
                                color = TextSecondary,
                                fontFamily = MonoFont,
                                fontSize = 10.sp,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                            )
                            mentionResults.forEachIndexed { index, result ->
                                ComposerAutocompleteMenuItem(
                                    selected = index == autocompleteHighlight,
                                    onClick = { selectFileMention(result) },
                                ) {
                                    Text(result.relativePath(), color = Cyan, fontFamily = MonoFont, fontSize = 12.sp)
                                }
                            }
                        }
                        DropdownMenu(
                            expanded = hostMenuOpen,
                            onDismissRequest = { skillMenuDismissed = true },
                            modifier = Modifier.widthIn(min = 300.dp, max = 460.dp),
                            properties = PopupProperties(focusable = false),
                        ) {
                            Text(
                                if (matchingHosts.isEmpty()) {
                                    "no hosts matching #${hostMention?.query.orEmpty()}"
                                } else {
                                    "hosts matching #${hostMention?.query.orEmpty()}"
                                },
                                color = TextSecondary,
                                fontFamily = MonoFont,
                                fontSize = 10.sp,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                            )
                            matchingHosts.forEachIndexed { index, host ->
                                ComposerAutocompleteMenuItem(
                                    selected = index == autocompleteHighlight,
                                    onClick = { selectHostMention(host) },
                                ) {
                                    ComposerHostMentionMenuContent(host)
                                }
                            }
                        }
                    }
                }
                },
                bottomBarLeading = {
                    ComposerProviderChip(
                        text = task.agent.label,
                        onClick = {},
                        enabled = false,
                        leadingContent = { AgentPillIcon(task.agent) },
                    )
                    ComposerModelChip(
                        text = followUpModelLabel,
                        onClick = {},
                        enabled = false,
                    )
                    Box {
                        ComposerPermissionsChip(
                            text = if (planModeActive) "Plan" else "Standard",
                            onClick = { permissionsMenuExpanded = true },
                        )
                        DropdownMenu(
                            expanded = permissionsMenuExpanded,
                            onDismissRequest = { permissionsMenuExpanded = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text(if (planModeActive) "Plan mode: on" else "Plan mode: off", color = TextPrimary) },
                                onClick = { services.agentRuns.updatePlanMode(task.id, !planModeActive) },
                            )
                            if (acpTask && availableAcpModes.isNotEmpty() && currentAcpMode != null) {
                                DropdownMenuItem(
                                    text = { Text("Mode: ${currentAcpMode.name}", color = TextPrimary) },
                                    onClick = { modeMenuExpanded = true; permissionsMenuExpanded = false },
                                )
                            }
                            val providerApp = services.agentRuns.providerAppContinuationLabel(task.id)
                            if (providerApp != null) {
                                DropdownMenuItem(
                                    text = { Text("Continue in $providerApp", color = TextPrimary) },
                                    onClick = {
                                        permissionsMenuExpanded = false
                                        scope.launch { services.agentRuns.openInProviderApp(task.id) }
                                    },
                                )
                            } else {
                                DropdownMenuItem(
                                    text = { Text("Open terminal", color = TextPrimary) },
                                    onClick = {
                                        permissionsMenuExpanded = false
                                        services.agentRuns.interactiveResumeCommand(task.id)?.let(copyText)
                                        scope.launch { services.agentRuns.openInTerminal(task.id) }
                                    },
                                )
                            }
                        }
                    }
                    if (acpTask && availableAcpModes.isNotEmpty() && currentAcpMode != null) {
                        DropdownMenu(
                            expanded = modeMenuExpanded,
                            onDismissRequest = { modeMenuExpanded = false },
                        ) {
                            availableAcpModes.forEach { mode ->
                                DropdownMenuItem(
                                    text = {
                                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text(
                                                mode.name,
                                                color = if (mode.id == currentAcpMode.id) Green else TextPrimary,
                                                fontFamily = MonoFont,
                                                fontSize = 12.sp,
                                            )
                                            mode.description?.takeIf { it.isNotBlank() }?.let { description ->
                                                Text(description, color = TextSecondary, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                            }
                                        }
                                    },
                                    onClick = {
                                        modeMenuExpanded = false
                                        services.agentRuns.setAcpSessionMode(task.id, mode.id)
                                    },
                                )
                            }
                        }
                    }
                },
                bottomBarTrailing = {
                    if (task.userInputRequest == null) {
                        ChatVoiceDictationButton(controller = voiceController, style = VoiceDictationButtonStyle.Bare)
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(AndySpace.Space1),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (sessionActive && canSendFollowUp) {
                                ChatSendButton(
                                    onClick = { submitFollowUp() },
                                    enabled = true,
                                    modifier = Modifier.padding(start = AndySpace.Space2),
                                )
                            }
                            ChatSendButton(
                                onClick = { submitFollowUp() },
                                enabled = canSendFollowUp,
                                isStopShown = sessionActive,
                                onStop = {
                                    scope.launch(Dispatchers.Default) { services.agentRuns.stop(task.id) }
                                },
                                modifier = Modifier.padding(start = AndySpace.Space2),
                            )
                        }
                    }
                },
                footer = if (voiceError != null || attachmentPasteError != null) {
                    {
                        voiceError?.let { err ->
                            Text(err, color = Rust, fontFamily = MonoFont, fontSize = 11.sp)
                        }
                        attachmentPasteError?.let { err ->
                            Text(err, color = Rust, fontFamily = MonoFont, fontSize = 11.sp)
                        }
                    }
                } else {
                    null
                },
            )
            previewAttachment?.let { attachment ->
                ChatTextAttachmentPreviewDialog(
                    label = attachment.displayName,
                    subtitle = attachment.metadataLabel(),
                    onDismiss = { previewAttachment = null },
                )
            }
        }
    }
    }
}

/**
 * Provides [handler] to [LocalOnOpenFileLink] through a reference-stable callback that reads the
 * latest handler at click time. Method references to local functions with default parameters
 * compile to `AdaptedFunctionReference`, whose `equals` compares only name/signature and ignores
 * captured task state — providing one directly lets a previous task's callback stay cached.
 */
@Composable
internal fun ProvideOnOpenFileLink(
    handler: (String) -> Boolean,
    content: @Composable () -> Unit,
) {
    // Wrap the parameter in an identity-compared lambda so rememberUpdatedState always sees the
    // new handler even when the caller passes an AdaptedFunctionReference.
    val latestHandler = rememberUpdatedState<(String) -> Boolean> { uri -> handler(uri) }
    val stableHandler = remember(latestHandler) {
        { uri: String -> latestHandler.value(uri) }
    }
    CompositionLocalProvider(LocalOnOpenFileLink provides stableHandler, content = content)
}

/** Embedded read/write preview of a host source file jumped to from a chat markdown link. */
@Composable
private fun FileLinkPreviewPane(
    state: FileLinkPreviewState,
    onTextChange: (path: String, text: String) -> Unit,
    onSave: (path: String, text: String) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    PanelCard(
        modifier = modifier,
        borderColor = Color.Transparent,
        contentPadding = PaddingValues(0.dp),
        verticalArrangement = Arrangement.Top,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    state.title,
                    color = TextPrimary,
                    fontFamily = DisplayFont,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp,
                )
                Text(
                    if (state.title == "Skill") {
                        state.requestedPath
                            .trimEnd('/', '\\')
                            .substringBeforeLast('/')
                            .substringBeforeLast('\\')
                            .substringAfterLast('/')
                            .substringAfterLast('\\')
                            .ifBlank { state.requestedPath.substringAfterLast('/').ifBlank { state.requestedPath } }
                            .let { name -> if (name.startsWith('/')) name else "/$name" }
                    } else {
                        state.requestedPath.substringAfterLast('/').ifBlank { state.requestedPath }
                    },
                    color = TextSecondary,
                    fontFamily = MonoFont,
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            OutlinedButton(onClick = onClose) { Text("Close", fontSize = 11.sp) }
        }
        when {
            state.loading -> Text(
                "Loading…",
                color = TextSecondary,
                fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 12.dp),
            )
            state.document != null -> Column(Modifier.fillMaxSize()) {
                state.error?.let { error ->
                    Text(
                        error,
                        color = Red,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
                if (state.title == "Skill") {
                    // Skills are markdown instructions — render them, don't open an editor.
                    val body = state.draft ?: state.document.content
                    Column(
                        Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        ChatMarkdown(body, lineHeight = 20.sp)
                    }
                } else {
                    HostCodeEditor(
                        path = state.document.path,
                        text = state.draft ?: state.document.content,
                        languageHint = state.document.languageHint,
                        modifier = Modifier.fillMaxSize(),
                        onTextChange = onTextChange,
                        onSave = onSave,
                        onClose = onClose,
                    )
                }
            }
            state.error != null -> Text(
                state.error,
                color = Red,
                fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 12.dp),
            )
        }
    }
}

@Composable
private fun AgentTaskHeader(
    task: AgentTask,
    terminalLive: Boolean,
    showDeleteDetailsActions: Boolean = true,
    detailsExpanded: Boolean? = null,
    onDetailsExpandedChange: ((Boolean) -> Unit)? = null,
    onCompleteBuild: (() -> Unit)? = null,
    onRetry: () -> Unit,
    onSignIn: (() -> Unit)? = null,
    onDelete: () -> Unit,
    /** Promotes a temporary chat to a persisted one; null for chats that are already permanent. */
    onKeep: (() -> Unit)? = null,
    onCopyPrompt: () -> Unit,
) {
    var localExpanded by remember(task.id) { mutableStateOf(false) }
    val expanded = detailsExpanded ?: localExpanded
    fun setExpanded(value: Boolean) {
        if (onDetailsExpandedChange != null) onDetailsExpandedChange(value) else localExpanded = value
    }
    val elapsedEnd = rememberElapsedEndMillis(
        taskId = task.id,
        finishedAtMillis = task.finishedAtMillis,
        task = task,
    )
    // Clock only while the expanded header actually shows a live elapsed string.
    var nowMillis by remember { mutableStateOf(currentTimeMillis()) }
    LaunchedEffect(expanded, task.id, task.status, task.finishedAtMillis) {
        if (!expanded || !isElapsedLive(task)) return@LaunchedEffect
        while (true) {
            nowMillis = currentTimeMillis()
            delay(1_000)
        }
    }
    Column(
        Modifier
            .fillMaxWidth()
            .bottomBorder(PaneDividerTint)
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        // Thread header — one compact 52dp row: provider glyph, title, quiet actions.
        Row(
            Modifier.fillMaxWidth().height(52.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AgentPillIcon(task.agent, Modifier.size(16.dp))
            Text(
                task.prompt.ifBlank { task.title },
                color = TextPrimary,
                fontFamily = DisplayFont,
                fontWeight = FontWeight.Medium,
                fontSize = 14.sp,
                lineHeight = 18.sp,
                maxLines = if (expanded) 2 else 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable { setExpanded(!expanded) },
            )
            if (!terminalLive) {
                Text(
                    "read-only",
                    color = AndyColors.TextTertiary,
                    fontFamily = DisplayFont,
                    fontSize = 11.sp,
                    maxLines = 1,
                )
            }
            // The chat is unrecoverable once closed, so say so where it cannot be missed.
            if (task.temporary) StatusTag("temporary", StatusDotVariant.Warning, accentColor = Yellow)
            if (terminalLive) {
                onCompleteBuild?.let { complete ->
                    AgentHeaderAction("complete", Green, complete)
                }
            }
            if (task.status == AgentStatus.Error) {
                onSignIn?.let { signIn -> AgentHeaderAction("open login", Cyan, signIn) }
                AgentHeaderAction("retry", Cyan, onRetry)
            }
            if (showDeleteDetailsActions) {
                onKeep?.let { keep -> AgentHeaderAction("keep chat", Green, keep) }
                AgentHeaderAction(if (task.temporary) "discard" else "delete", TextSecondary, onDelete)
                AgentHeaderAction(
                    label = if (expanded) "hide details" else "details",
                    onClick = { setExpanded(!expanded) },
                )
            }
        }

        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn(tween(140)) + expandVertically(tween(180)),
            exit = fadeOut(tween(100)) + shrinkVertically(tween(140)),
        ) {
            Column(
                Modifier.padding(top = 4.dp, bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(AndySpace.Space3),
            ) {
                AgentHeaderInfoRow(
                    label = "agent",
                    value = "${task.agent.label} · ${task.modelConfigurationLabel()}",
                )
                AgentHeaderInfoRow(
                    label = "workspace",
                    value = task.cwd ?: "no project context",
                )

                task.goal?.let { goal ->
                    AgentHeaderInfoRow(
                        label = "goal",
                        value = goal,
                        valueColor = Green.copy(alpha = 0.9f),
                    )
                }

                AgentContextWindowIndicator(task)

                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    AgentHeaderAction("copy prompt", TextSecondary, onCopyPrompt)
                    Spacer(Modifier.weight(1f))
                    formatElapsed(task.startedAtMillis, elapsedEnd, nowMillis)?.let {
                        Text(it, color = TextSecondary, fontFamily = MonoFont, fontSize = 10.sp)
                    }
                    formatCost(task.totalCostUsd, task.costIsEstimated)?.let {
                        Text(it, color = TextSecondary, fontFamily = MonoFont, fontSize = 10.sp)
                    }
                }
            }
        }
    }
}

@Composable
fun AgentHeaderAction(
    label: String,
    color: Color = TextSecondary,
    onClick: () -> Unit,
) {
    Text(
        label,
        color = color.copy(alpha = 0.88f),
        fontFamily = DisplayFont,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        modifier = Modifier
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(onClick = onClick)
            .padding(horizontal = AndySpace.Space2, vertical = AndySpace.Space1),
    )
}

@Composable
private fun AgentHeaderInfoRow(
    label: String,
    value: String,
    valueColor: Color = TextSecondary,
) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(AndySpace.Space3),
    ) {
        Text(
            label,
            color = TextSecondary.copy(alpha = 0.62f),
            fontFamily = MonoFont,
            fontWeight = FontWeight.SemiBold,
            fontSize = 9.sp,
            modifier = Modifier.width(58.dp),
        )
        Text(
            value,
            color = valueColor,
            fontFamily = MonoFont,
            fontSize = 10.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

/** Compact context-window status for the chat header; hidden until a provider reports it. */
@Composable
private fun AgentContextWindowIndicator(task: AgentTask) {
    val liveContext = task.contextTokens
    val turnInput = task.inputTokens
    val used = liveContext ?: turnInput ?: return
    val capacity = task.contextWindowTokens
    val fraction = capacity?.takeIf { it > 0 }?.let { (used.toFloat() / it).coerceIn(0f, 1f) }
    val color = when {
        fraction == null -> TextSecondary
        fraction >= 0.9f -> Red
        fraction >= 0.75f -> app.andy.ui.theme.Yellow
        else -> Cyan
    }
    val label = agentContextWindowLabel(task)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            color = color,
            fontFamily = MonoFont,
            fontSize = 9.sp,
            lineHeight = 12.sp,
            maxLines = 1,
        )
        fraction?.let { progress ->
            Box(
                Modifier
                    .weight(1f)
                    .height(3.dp)
                    .background(Border, RoundedCornerShape(AndyRadius.Pill)),
            ) {
                Box(
                    Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(progress)
                        .background(color, RoundedCornerShape(AndyRadius.Pill)),
                )
            }
        }
    }
}

fun agentContextWindowLabel(task: AgentTask): String {
    val liveContext = task.contextTokens
    val turnInput = task.inputTokens
    val used = liveContext ?: turnInput ?: return ""
    val capacity = task.contextWindowTokens
    val fraction = capacity?.takeIf { it > 0 }?.let { (used.toFloat() / it).coerceIn(0f, 1f) }
    return buildString {
        when {
            capacity == null || capacity <= 0 -> {
                append("context ")
                append(formatCompactTokenCount(used))
                append(" input · limit not reported")
            }
            else -> {
                append("context ")
                append(formatCompactTokenCount(used))
                append(" / ")
                append(formatCompactTokenCount(capacity))
                append(" · ")
                append((fraction!! * 100).toInt())
                append('%')
            }
        }
    }
}

fun formatCompactTokenCount(value: Long): String = when {
    value >= 1_000_000 -> "${value / 1_000_000}.${(value % 1_000_000) / 100_000}M"
    value >= 1_000 -> "${value / 1_000}.${(value % 1_000) / 100}k"
    else -> value.toString()
}

private data class SlashCommand(val start: Int, val end: Int, val query: String)

/** Finds a slash token only while the cursor is effectively at the end of the prompt. */
private fun findActiveSlashCommand(text: String): SlashCommand? {
    val match = Regex("(?:^|\\s)/([A-Za-z0-9:_-]*)$").find(text) ?: return null
    val tokenStart = match.range.first + if (match.value.startsWith('/') ) 0 else 1
    return SlashCommand(start = tokenStart, end = text.length, query = match.groupValues[1])
}

private fun String.referencesSkill(skill: AgentSkill): Boolean =
    Regex("(?:^|\\s)/${Regex.escape(skill.name)}(?=\\s|$)").containsMatchIn(this)

private fun String.removeSelectedSkill(skill: AgentSkill): String =
    replace(Regex("(?:^|\\s)/${Regex.escape(skill.name)}(?=\\s|$)"), " ")
        .replace(Regex(" {2,}"), " ")
        .trim()
