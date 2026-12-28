package app.andy.desktop.service

import app.andy.desktop.service.remote.SshRemoteProbes
import app.andy.desktop.service.agents.AgentCliLocator
import app.andy.desktop.service.agents.DesktopAgentRunService
import app.andy.desktop.service.agents.DesktopAgentTaskStore
import app.andy.desktop.service.agents.WorktreeManager
import app.andy.desktop.service.agents.acp.AcpTranscriptStore
import app.andy.desktop.service.agents.defaultAndyAgentArtifactsDir
import app.andy.desktop.service.agents.discoverAgentSkills
import app.andy.desktop.service.agents.discoverKnownAgentSkillNames
import app.andy.desktop.service.agents.providerDesktopContinuation
import app.andy.model.AgentChangeSummary
import app.andy.model.AgentThreadChangeSnapshot
import app.andy.model.AgentCliIssue
import app.andy.model.AgentCliStatus
import app.andy.model.AgentContextualProvenance
import app.andy.model.AgentEvent
import app.andy.model.AgentFileDiff
import app.andy.model.AgentKind
import app.andy.model.AgentLaneKind
import app.andy.model.acpSupportedWithoutDaemonMetadata
import app.andy.model.defaultLane
import app.andy.model.hasVendorCli
import app.andy.model.isModelBackend
import app.andy.model.AgentPlanEntry
import app.andy.model.AgentSlashCommand
import app.andy.model.AgentToolKind
import app.andy.model.AgentToolState
import app.andy.model.AgentUserInputOption
import app.andy.model.AgentUserInputOrigin
import app.andy.model.AgentUserInputQuestion
import app.andy.model.AgentUserInputRequest
import app.andy.model.AgentModelOption
import app.andy.model.AgentProviderDefaults
import app.andy.model.AgentProviderQuota
import app.andy.model.AgentQueuedFollowUp
import app.andy.model.AgentQuotaAccess
import app.andy.model.AgentQuotaSource
import app.andy.model.AgentQuotaWindow
import app.andy.model.AgentSessionMode
import app.andy.model.AgentSkill
import app.andy.model.AgentTask
import app.andy.model.AgentTaskDraft
import app.andy.model.KnownHost
import app.andy.model.KnownHostSource
import app.andy.model.TranscriptSearchHit
import app.andy.model.Automation
import app.andy.model.AutomationDraft
import app.andy.model.WorktreeBaseOption
import app.andy.model.WorktreeDeleteOutcome
import app.andy.model.WorktreeMergeOutcome
import app.andy.model.WorktreeNode
import app.andy.model.GitBranchInfo
import app.andy.model.WorkingTreeStatus
import app.andy.model.ProjectAgentProfile
import app.andy.model.ProjectBuildPairDraft
import app.andy.model.ProjectSpecDraft
import app.andy.model.ProjectTaskKind
import app.andy.model.ProjectWorkflowState
import app.andy.service.AgentRunService
import app.andy.service.AutomationService
import app.andy.service.ChatAttachmentService
import app.andy.service.CommandResult
import app.andy.service.ProjectWorkflowService
import app.andy.service.UnavailableChatAttachmentService
import app.andy.model.AgentAttachment
import app.andy.terminal.TmuxAndy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.Channels
import java.nio.channels.SocketChannel
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Thin MCP client that implements [AgentRunService] / [ProjectWorkflowService] by
 * calling tools on `andyd` over a Unix domain socket.
 *
 * Terminal attach is bridged to a local [DesktopAgentRunService] in TmuxWithAttach mode
 * so the Compose GUI can still embed BossTerm.
 */
class McpAgentRunClient(
    private val scope: CoroutineScope,
    private val socketPath: File,
    private val cliLocator: AgentCliLocator = AgentCliLocator(),
    /**
     * Local staging service on the GUI host. Remote chat mutations upload through
     * chat.attachment_* before sending daemon-side descriptors.
     */
    private val localAttachments: ChatAttachmentService = UnavailableChatAttachmentService,
    /**
     * Local-daemon fallback used ONLY when talking to a local `andyd` that predates the
     * `host.list` MCP tool. Leave null for SSH-remoted clients so local hosts never leak into
     * a remote host's `#` menu.
     */
    private val fallbackKnownHosts: (suspend (forceRefresh: Boolean) -> List<KnownHost>)? = null,
) : AgentRunService, ProjectWorkflowService, AutomationService {
    private val json = Json { ignoreUnknownKeys = true }
    private val idSeq = AtomicLong(1)
    private val localWorktrees = WorktreeManager()
    @Volatile private var sshProbeTarget: String? = null
    @Volatile private var sshProbes: SshRemoteProbes? = null

    /** Enable SSH-based git/skill discovery while the GUI is remoted to [target]. */
    fun setSshProbeTarget(target: String?, controlPath: java.io.File? = null) {
        sshProbeTarget = target?.trim()?.takeIf { it.isNotBlank() }
        sshProbes = sshProbeTarget?.let { SshRemoteProbes(it, controlPath) }
        if (sshProbes != null) {
            refreshKnownHosts()
        }
    }

    private val _tasks = MutableStateFlow<List<AgentTask>>(emptyList())
    override val tasks: StateFlow<List<AgentTask>> = _tasks.asStateFlow()
    private val tasksLoaded = CompletableDeferred<Unit>()
    /**
     * Keep a successful delete reflected in the UI while an in-flight or periodic daemon
     * refresh may still be returning the previous list.
     */
    private val locallyDeletedTaskIds = ConcurrentHashMap.newKeySet<String>()
    /**
     * Chats the user has read locally while waiting for the daemon to persist
     * [AgentTask.unread] = false. Prevents periodic refresh from re-badging them.
     */
    private val clientReadTaskIds = ConcurrentHashMap.newKeySet<String>()

    /** Ids whose `chat.mark_read` RPC the daemon has acknowledged; see [dropSettledClientReads]. */
    private val daemonAckedReadTaskIds = ConcurrentHashMap.newKeySet<String>()
    private val clientViewingTaskId = java.util.concurrent.atomic.AtomicReference<String?>(null)
    private val _viewingTaskId = MutableStateFlow<String?>(null)
    override val viewingTaskId: StateFlow<String?> = _viewingTaskId

    /** Window visibility/focus. An open chat only counts as watched while the window is up. */
    @Volatile
    private var appForeground: Boolean = true

    /**
     * Serializes `chat.set_app_focus` RPCs. Each [callTool] opens its own Unix connection and
     * the daemon handles connections concurrently, so unsynchronized sends can land out of
     * order and leave the daemon believing the window is foreground after it went away —
     * exactly the state that suppresses the badge this focus tracking exists to produce.
     */
    private val appFocusRpcMutex = Mutex()

    /** Last value the daemon accepted, so redundant transitions do not re-send. */
    private var lastSentAppForeground: Boolean? = null

    private val _cliStatuses = MutableStateFlow<List<AgentCliStatus>>(emptyList())
    override val cliStatuses: StateFlow<List<AgentCliStatus>> = _cliStatuses.asStateFlow()

    /** Daemon-reported ACP capabilities, so a newer GUI never offers a lane an older daemon cannot run. */
    private val daemonAcpSupport = ConcurrentHashMap<AgentKind, Boolean>()

    private val _providerModels = MutableStateFlow<Map<AgentKind, List<AgentModelOption>>>(emptyMap())
    override val providerModels: StateFlow<Map<AgentKind, List<AgentModelOption>>> = _providerModels.asStateFlow()

    private val _providerQuotas = MutableStateFlow<Map<AgentKind, AgentProviderQuota>>(emptyMap())
    override val providerQuotas: StateFlow<Map<AgentKind, AgentProviderQuota>> = _providerQuotas.asStateFlow()

    private val _quotaAccess = MutableStateFlow(AgentQuotaAccess())
    override val quotaAccess: StateFlow<AgentQuotaAccess> = _quotaAccess.asStateFlow()

    private val _providerDefaults = MutableStateFlow<Map<AgentKind, AgentProviderDefaults>>(emptyMap())
    override val providerDefaults: StateFlow<Map<AgentKind, AgentProviderDefaults>> = _providerDefaults.asStateFlow()

    private val _lastUsedAgent = MutableStateFlow<AgentKind?>(null)
    override val lastUsedAgent: StateFlow<AgentKind?> = _lastUsedAgent.asStateFlow()

    private val _localModelBackends = MutableStateFlow<Map<AgentKind, Boolean>>(emptyMap())
    override val localModelBackends: StateFlow<Map<AgentKind, Boolean>> = _localModelBackends.asStateFlow()
    private val _openRouterKeyPresent = MutableStateFlow(false)
    override val openRouterKeyPresent: StateFlow<Boolean> = _openRouterKeyPresent.asStateFlow()

    private val _knownHosts = MutableStateFlow<List<KnownHost>>(emptyList())
    override val knownHosts: StateFlow<List<KnownHost>> = _knownHosts.asStateFlow()

    private val _projects = MutableStateFlow<Map<String, ProjectWorkflowState>>(emptyMap())
    override val projects: StateFlow<Map<String, ProjectWorkflowState>> = _projects.asStateFlow()
    private val _automations = MutableStateFlow<List<Automation>>(emptyList())
    override val automations: StateFlow<List<Automation>> = _automations.asStateFlow()

    private data class SkillScope(val agent: AgentKind, val directory: String?)
    private data class KnownSkillScope(val directory: String?)

    private val skillFlows = ConcurrentHashMap<SkillScope, MutableStateFlow<List<AgentSkill>>>()
    private val loadedSkillScopes = ConcurrentHashMap.newKeySet<SkillScope>()
    private val knownSkillNameFlows = ConcurrentHashMap<KnownSkillScope, MutableStateFlow<Set<String>>>()
    private val loadedKnownSkillScopes = ConcurrentHashMap.newKeySet<KnownSkillScope>()
    private val emptyEvents = MutableStateFlow<List<AgentEvent>>(emptyList())
    private val eventFlows = ConcurrentHashMap<String, MutableStateFlow<List<AgentEvent>>>()
    private val eventLoads = ConcurrentHashMap.newKeySet<String>()
    private val sharedAgentArtifactsDir = defaultAndyAgentArtifactsDir()
    private val sharedAgentTaskStore = DesktopAgentTaskStore(transcriptsDir = sharedAgentArtifactsDir)
    private val localTranscriptStore = AcpTranscriptStore(fileFor = { taskId ->
        val compressed = _tasks.value.firstOrNull { it.id == taskId }?.transcriptCompressed == true ||
            sharedAgentTaskStore.archiveFile(taskId).isFile
        File(sharedAgentTaskStore.resolvedContentDirBlocking(taskId, compressed), "transcript.jsonl")
    })

    private var localBridge: DesktopAgentRunService? = null

    private val _interactiveTerminalTaskIds = MutableStateFlow<Set<String>>(emptySet())
    /** Mirrors the local terminal bridge, which owns the BossTerm viewers this GUI hosts. */
    override val interactiveTerminalTaskIds: StateFlow<Set<String>> =
        _interactiveTerminalTaskIds.asStateFlow()

    private val _attachedTerminalTaskIds = MutableStateFlow<Set<String>>(emptySet())
    override val attachedTerminalTaskIds: StateFlow<Set<String>> =
        _attachedTerminalTaskIds.asStateFlow()

    init {
        scope.launch {
            while (isActive) {
                runCatching { refreshTasks() }
                runCatching { refreshAutomations() }
                delay(2_000)
            }
        }
        refreshOpenRouterKeyStatus()
        refreshKnownHosts()
    }

    override suspend fun loadKnownHosts(forceRefresh: Boolean): List<KnownHost> {
        val raw = runCatching {
            callTool(
                "host.list",
                if (forceRefresh) mapOf("refresh" to JsonPrimitive(true)) else emptyMap(),
            )
        }.getOrNull()
        val arr = raw?.let { runCatching { json.parseToJsonElement(it).jsonArray }.getOrNull() }
        if (arr != null) {
            val parsed = arr.mapNotNull { element ->
                val obj = element as? JsonObject ?: return@mapNotNull null
                val token = obj.string("token")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val sshTarget = obj.string("sshTarget")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val displayName = obj.string("displayName")?.takeIf { it.isNotBlank() } ?: token
                val sources = obj["sources"]?.jsonArray?.mapNotNull { s ->
                    val name = s.jsonPrimitive.contentOrNull ?: return@mapNotNull null
                    KnownHostSource.entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
                }.orEmpty()
                KnownHost(
                    token = token,
                    displayName = displayName,
                    sshTarget = sshTarget,
                    address = obj.string("address")?.takeIf { it.isNotBlank() },
                    user = obj.string("user")?.takeIf { it.isNotBlank() },
                    port = obj["port"]?.jsonPrimitive?.contentOrNull?.toIntOrNull(),
                    os = obj.string("os")?.takeIf { it.isNotBlank() },
                    sources = sources,
                )
            }
            _knownHosts.value = parsed
            return parsed
        }
        // Older andyd without `host.list`: fall back to SSH probe when remoted, or local
        // discovery when connected to a local daemon.
        val probes = sshProbes
        val localFallback = fallbackKnownHosts
        val fallback = when {
            probes != null -> runCatching { probes.discoverKnownHosts() }.getOrNull()
            localFallback != null -> runCatching { localFallback.invoke(forceRefresh) }.getOrNull()
            else -> null
        }
        if (fallback != null) {
            _knownHosts.value = fallback
            return fallback
        }
        return _knownHosts.value
    }

    override fun refreshKnownHosts() {
        scope.launch { runCatching { loadKnownHosts(forceRefresh = true) } }
    }

    fun attachLocalTerminalBridge(local: DesktopAgentRunService) {
        localBridge = local
        scope.launch {
            local.interactiveTerminalTaskIds.collect { _interactiveTerminalTaskIds.value = it }
        }
        scope.launch {
            local.attachedTerminalTaskIds.collect { _attachedTerminalTaskIds.value = it }
        }
    }

    /** Local BossTerm/tmux-attach host used by [app.andy.ui.agents.AgentTerminalSurface]. */
    fun terminalHost(): DesktopAgentRunService? = localBridge

    fun reconcileStaleActiveTaskIfNeeded(taskId: String) {
        // Repair is tied to the chat being mounted, not to window focus.
        if (clientViewingTaskId.get() != taskId && localBridge?.isChatOpen(taskId) != true) return
        scope.launch {
            runCatching {
                callTool("chat.reconcile", mapOf("taskId" to JsonPrimitive(taskId)))
            }
            runCatching { refreshTasks() }
        }
    }

    private fun acknowledgeRead(taskId: String) {
        clientReadTaskIds += taskId
        // This ack is pending again until its own RPC lands; an earlier settle marker would
        // otherwise retire it on the next refresh and flash the badge back.
        daemonAckedReadTaskIds -= taskId
        patchTask(taskId) { it.copy(unread = false) }
    }

    // While the window is away the open chat must keep whatever unread the daemon reports;
    // merging it as "viewing" would wipe the badge the user is meant to come back to.
    private fun viewingTaskIdsForMerge(): Set<String> =
        if (appForeground) clientViewingTaskId.get()?.let(::setOf).orEmpty() else emptySet()

    private suspend fun refreshTasks() {
        try {
            refreshComposerOptions()
            refreshProviderDefaults()
            // Snapshot before the fetch: the list we are about to request is produced after the
            // daemon acknowledged these reads, so it already reflects them.
            val settledReads = daemonAckedReadTaskIds.toSet()
            val raw = callTool("chat.list", emptyMap())
            val arr = runCatching { json.parseToJsonElement(raw).jsonArray }.getOrNull()
            if (arr == null) return
            // Keep a lightweight task list for the GUI; lifecycle fields must round-trip so
            // badges/labels match the daemon (startedAtMillis drives isQueued).
            val refreshedTasks = arr.mapNotNull { el -> parseListedTask(el.jsonObject) }
            dropSettledClientReads(clientReadTaskIds, daemonAckedReadTaskIds, settledReads)
            dropConfirmedClientReads(clientReadTaskIds, refreshedTasks)
            _tasks.value = mergeRefreshedAgentTasks(
                refreshed = refreshedTasks,
                clientReadTaskIds = clientReadTaskIds,
                viewingTaskIds = viewingTaskIdsForMerge(),
            ).filterNot { it.id in locallyDeletedTaskIds }
            locallyDeletedTaskIds.removeAll { deletedId -> refreshedTasks.none { it.id == deletedId } }
        } finally {
            // Always complete — parse/RPC failure must not hang plugin attach forever.
            if (!tasksLoaded.isCompleted) tasksLoaded.complete(Unit)
        }
    }

    override suspend fun awaitTasksLoaded() {
        tasksLoaded.await()
    }

    private suspend fun refreshAutomations() {
        val raw = runCatching { callTool("automation.list", emptyMap()) }.getOrNull() ?: return
        val parsed = runCatching {
            json.decodeFromString(kotlinx.serialization.builtins.ListSerializer(Automation.serializer()), raw)
        }.getOrNull() ?: return
        _automations.value = parsed
    }

    private fun parseListedTask(obj: JsonObject): AgentTask? {
        val id = obj.string("id") ?: return null
        val agentName = obj.string("agent") ?: return null
        val agent = AgentKind.entries.firstOrNull { it.name == agentName } ?: return null
        val statusName = obj.string("status")
        val exitCodeRaw = obj.long("exitCode")
        return AgentTask(
            id = id,
            title = obj.string("title") ?: id,
            prompt = obj.string("prompt")?.takeIf { it.isNotBlank() } ?: obj.string("title").orEmpty(),
            agent = agent,
            // The daemon has already resolved legacy artifacts and persists the authoritative
            // lane. Re-inferring locally would see both ACP and terminal artifacts after a
            // handoff and could remount the wrong surface.
            lane = AgentLaneKind.entries.firstOrNull { it.name == obj.string("lane") } ?: agent.defaultLane(),
            projectId = obj.string("projectId")?.takeIf { it.isNotBlank() },
            cwd = obj.string("cwd")?.takeIf { it.isNotBlank() },
            status = app.andy.model.AgentStatus.entries.firstOrNull { it.name == statusName },
            stoppedByUser = obj.bool("stoppedByUser"),
            resumable = obj.bool("resumable"),
            interrupted = obj.bool("interrupted"),
            statusConfident = obj.bool("statusConfident"),
            vendorSessionId = obj.string("vendorSessionId")?.takeIf { it.isNotBlank() },
            acpSessionId = obj.string("acpSessionId")?.takeIf { it.isNotBlank() },
            stopReason = obj.string("stopReason")?.takeIf { it.isNotBlank() },
            errorMessage = obj.string("errorMessage")?.takeIf { it.isNotBlank() },
            userInputRequest = parseUserInputRequest(obj["userInputRequest"] as? JsonObject),
            createdAtMillis = obj.long("createdAtMillis") ?: 0L,
            startedAtMillis = obj.long("startedAtMillis")?.takeIf { it > 0 },
            finishedAtMillis = obj.long("finishedAtMillis")?.takeIf { it > 0 },
            exitCode = exitCodeRaw?.takeUnless { it == Int.MIN_VALUE.toLong() }?.toInt(),
            unread = obj.bool("unread"),
            archived = obj.bool("archived"),
            transcriptCompressed = obj.bool("transcriptCompressed"),
            planMode = obj.bool("planMode"),
            queuedFollowUps = obj["queuedFollowUps"]?.jsonArray?.mapNotNull { element ->
                val queued = element.jsonObject
                val text = queued.string("text") ?: return@mapNotNull null
                AgentQueuedFollowUp(
                    text = text,
                    contextBundleIds = queued["contextBundleIds"]?.jsonArray
                        ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                        .orEmpty(),
                )
            }.orEmpty(),
            originDir = obj.string("originDir")?.takeIf { it.isNotBlank() },
            useWorktree = obj.bool("useWorktree"),
            worktreePath = obj.string("worktreePath")?.takeIf { it.isNotBlank() },
            branchName = obj.string("branchName")?.takeIf { it.isNotBlank() },
            ownsWorktree = obj.bool("ownsWorktree"),
            parentWorktreeTaskId = obj.string("parentWorktreeTaskId")?.takeIf { it.isNotBlank() },
            parentChatTaskId = obj.string("parentChatTaskId")?.takeIf { it.isNotBlank() },
            attachAndyMcp = obj.bool("attachAndyMcp"),
            automationId = obj.string("automationId")?.takeIf { it.isNotBlank() },
            automationNotifyFailedOnly = obj.bool("automationNotifyFailedOnly"),
            automationSuppressOsNotify = obj.bool("automationSuppressOsNotify"),
        )
    }

    private fun parseUserInputRequest(obj: JsonObject?): AgentUserInputRequest? {
        obj ?: return null
        val questions = obj["questions"]?.jsonArray?.mapNotNull { element ->
            val question = element.jsonObject
            val options = question["options"]?.jsonArray?.map { option ->
                val value = option.jsonObject
                AgentUserInputOption(value.string("label").orEmpty(), value.string("description").orEmpty())
            }.orEmpty()
            AgentUserInputQuestion(
                id = question.string("id").orEmpty(),
                header = question.string("header").orEmpty(),
                question = question.string("question").orEmpty(),
                options = options,
                allowFreeform = question["allowFreeform"]?.jsonPrimitive?.booleanOrNull ?: true,
                multiSelect = question["multiSelect"]?.jsonPrimitive?.booleanOrNull == true,
            )
        }.orEmpty()
        if (questions.isEmpty()) return null
        return AgentUserInputRequest(
            id = obj.string("id").orEmpty(),
            questions = questions,
            origin = AgentUserInputOrigin.entries.firstOrNull { it.name == obj.string("origin") }
                ?: AgentUserInputOrigin.Artifact,
        )
    }

    private fun parseRemoteEvent(element: kotlinx.serialization.json.JsonElement): AgentEvent? {
        val obj = element as? JsonObject ?: return null
        val atMillis = obj.long("atMillis") ?: return null
        return when (obj.string("type")) {
            "session" -> AgentEvent.SessionStarted(atMillis, obj.string("sessionId"), obj.string("model"))
            "assistant" -> AgentEvent.AssistantText(atMillis, obj.string("text").orEmpty(), obj.bool("stream"))
            "thinking" -> AgentEvent.Thinking(atMillis, obj.string("text").orEmpty(), obj.bool("stream"))
            "user" -> AgentEvent.UserMessage(
                atMillis = atMillis,
                text = obj.string("text").orEmpty(),
                skills = obj["skills"]?.jsonArray?.map { skill ->
                    val value = skill.jsonObject
                    AgentSkill(
                        name = value.string("name").orEmpty(),
                        description = value.string("description").orEmpty(),
                        path = value.string("path").orEmpty(),
                        userInvocable = value["userInvocable"]?.jsonPrimitive?.booleanOrNull ?: true,
                    )
                }.orEmpty(),
                imagePaths = obj["images"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty(),
                attachments = obj["attachments"]?.jsonArray?.map { it.jsonObject.toAgentAttachment() }.orEmpty(),
            )
            "tool" -> AgentEvent.ToolCall(
                atMillis = atMillis,
                toolName = obj.string("toolName").orEmpty(),
                summary = obj.string("summary").orEmpty(),
                detail = obj.string("detail").orEmpty(),
                toolCallId = obj.string("toolCallId")?.takeIf { it.isNotBlank() },
                kind = AgentToolKind.entries.firstOrNull { it.name == obj.string("kind") },
                state = AgentToolState.entries.firstOrNull { it.name == obj.string("state") } ?: AgentToolState.Completed,
                locations = obj["locations"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty(),
                startedAtMillis = obj.long("startedAtMillis")?.takeIf { it > 0 },
                endedAtMillis = obj.long("endedAtMillis")?.takeIf { it > 0 },
            )
            "tool-result" -> AgentEvent.ToolResult(atMillis, obj.string("toolName"), obj.string("summary").orEmpty(), obj.string("detail").orEmpty(), obj.bool("isError"))
            "error" -> AgentEvent.TaskError(atMillis, obj.string("text").orEmpty())
            "result" -> AgentEvent.TaskResult(
                atMillis = atMillis,
                success = obj.bool("success"),
                finalText = obj.string("finalText"),
                costUsd = obj["costUsd"]?.jsonPrimitive?.doubleOrNull,
                costIsEstimated = obj.bool("costEstimated"),
                inputTokens = obj.long("inputTokens"),
                outputTokens = obj.long("outputTokens"),
                durationMs = obj.long("durationMs"),
            )
            "usage" -> AgentEvent.ContextUsage(atMillis, obj.long("usedTokens"), obj.long("windowTokens"))
            "plan" -> AgentEvent.PlanUpdate(
                atMillis,
                obj["entries"]?.jsonArray?.map { entry ->
                    AgentPlanEntry(entry.jsonObject.string("content").orEmpty(), entry.jsonObject.string("status").orEmpty())
                }.orEmpty(),
                obj.string("markdown"),
            )
            "mode" -> AgentEvent.ModeChanged(atMillis, obj.string("modeId").orEmpty())
            "modes" -> AgentEvent.AvailableModes(
                atMillis = atMillis,
                modes = obj["modes"]?.jsonArray?.map { mode ->
                    val value = mode.jsonObject
                    AgentSessionMode(
                        id = value.string("id").orEmpty(),
                        name = value.string("name").orEmpty(),
                        description = value.string("description"),
                    )
                }.orEmpty(),
                currentModeId = obj.string("currentModeId"),
            )
            "session-info" -> obj.string("title")?.takeIf { it.isNotBlank() }?.let {
                AgentEvent.SessionInfo(atMillis, it)
            }
            "commands" -> AgentEvent.AvailableCommands(atMillis, obj["commands"]?.jsonArray?.map { command ->
                AgentSlashCommand(command.jsonObject.string("name").orEmpty(), command.jsonObject.string("description").orEmpty(), command.jsonObject.string("inputHint"))
            }.orEmpty())
            "permission" -> AgentEvent.PermissionRequest(atMillis, obj.string("requestId").orEmpty(), obj.string("toolName").orEmpty(), obj.string("question").orEmpty(), obj["options"]?.jsonArray?.map { option ->
                AgentUserInputOption(option.jsonObject.string("label").orEmpty(), option.jsonObject.string("description").orEmpty())
            }.orEmpty())
            "permission-resolved" -> AgentEvent.PermissionResolved(
                atMillis,
                obj.string("requestId").orEmpty(),
                obj.string("optionId").orEmpty(),
                obj.bool("allowed"),
                obj.string("note"),
            )
            "raw" -> AgentEvent.Raw(atMillis, obj.string("line").orEmpty())
            else -> null
        }
    }

    /** Serializes provenance for `chat.start`; never includes a local filesystem path. */
    private fun AgentContextualProvenance.toJsonObject(): JsonObject = buildJsonObject {
        put("sourceKind", sourceKind.name)
        investigationId?.let { put("investigationId", it) }
        eventId?.let { put("eventId", it) }
        playbackMillis?.let { put("playbackMillis", it) }
        networkExchangeId?.let { put("networkExchangeId", it) }
        crashId?.let { put("crashId", it) }
        hierarchyNodeId?.let { put("hierarchyNodeId", it) }
        packageName?.let { put("packageName", it) }
        kanbanCardId?.let { put("kanbanCardId", it) }
    }

    /** Descriptor-only serialization for managed text attachments (never bodies). */
    private fun app.andy.model.AgentAttachment.toJsonObject(): JsonObject = buildJsonObject {
        put("id", id)
        put("displayName", displayName)
        put("kind", kind.name)
        put("mediaType", mediaType)
        put("byteCount", byteCount)
        lineCount?.let { put("lineCount", it) }
        put("sha256", sha256)
        relativePath?.let { put("relativePath", it) }
    }

    /** Inverse of [app.andy.model.AgentAttachment.toJsonObject], for descriptors echoed back on transcript events. */
    private fun JsonObject.toAgentAttachment(): app.andy.model.AgentAttachment = app.andy.model.AgentAttachment(
        id = string("id").orEmpty(),
        displayName = string("displayName").orEmpty(),
        kind = app.andy.model.AgentAttachmentKind.entries.firstOrNull { it.name == string("kind") }
            ?: app.andy.model.AgentAttachmentKind.Text,
        mediaType = string("mediaType") ?: "text/plain; charset=utf-8",
        byteCount = long("byteCount") ?: 0L,
        lineCount = long("lineCount")?.takeIf { it > 0 },
        sha256 = string("sha256").orEmpty(),
        relativePath = string("relativePath"),
    )

    private fun JsonObject.string(key: String): String? =
        this[key]?.jsonPrimitive?.contentOrNull

    private fun JsonObject.bool(key: String): Boolean =
        this[key]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull()
            ?: this[key]?.jsonPrimitive?.booleanOrNull
            ?: false

    private fun JsonObject.long(key: String): Long? =
        this[key]?.jsonPrimitive?.contentOrNull?.toLongOrNull()
            ?: this[key]?.jsonPrimitive?.longOrNull

    private fun patchTask(taskId: String, transform: (AgentTask) -> AgentTask) {
        _tasks.value = _tasks.value.map { if (it.id == taskId) transform(it) else it }
    }

    private fun callTaskMutation(tool: String, taskId: String, onApplied: (() -> Unit)? = null) {
        scope.launch {
            runCatching {
                callTool(tool, mapOf("taskId" to JsonPrimitive(taskId)))
            }.onSuccess {
                onApplied?.invoke()
            }.onFailure { error ->
                // Local clientReadTaskIds clear the badge for this session only;
                // if the daemon RPC fails (e.g. stale andyd without chat.mark_read),
                // unread returns after GUI restart.
                System.err.println("andy: $tool failed for $taskId: ${error.message}")
            }
            runCatching { refreshTasks() }
        }
    }

    private suspend fun refreshComposerOptions() {
        val raw = runCatching { callTool("chat.composer_options", emptyMap()) }.getOrNull() ?: return
        val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return
        val agents = root["agents"]?.jsonArray ?: return
        val fromDaemon = agents.mapNotNull(::parseDaemonAgentStatus).associateBy { it.kind }
        val localByKind = if (fromDaemon.keys.containsAll(AgentKind.entries)) {
            emptyMap()
        } else {
            withContext(Dispatchers.IO) { cliLocator.locateAll(emptyMap()).associateBy { it.kind } }
        }
        _cliStatuses.value = AgentKind.entries.filter { it.hasVendorCli }.map { kind ->
            fromDaemon[kind] ?: statusForDaemonUnknownAgent(kind, localByKind[kind])
        }
        applyDaemonAcpSupport()
        _localModelBackends.value = agents.mapNotNull { element ->
            val obj = element.jsonObject
            val kind = AgentKind.entries.firstOrNull { it.name == obj.string("id") } ?: return@mapNotNull null
            if (!kind.isModelBackend) return@mapNotNull null
            val reachable = obj["reachable"]?.jsonPrimitive?.booleanOrNull
                ?: obj["reachable"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull()
                ?: false
            kind to reachable
        }.toMap()
        root["models"]?.jsonObject?.let { models ->
            _providerModels.value = models.mapNotNull { (name, element) ->
                val kind = AgentKind.entries.firstOrNull { it.name == name } ?: return@mapNotNull null
                val options = element.jsonArray.mapNotNull { item ->
                    val obj = item.jsonObject
                    val id = obj.string("id")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    AgentModelOption(id = id, label = obj.string("label") ?: id, efforts = emptyList())
                }
                kind to options
            }.toMap()
        }
    }

    private suspend fun refreshProviderDefaults() {
        val raw = runCatching { callTool("chat.provider_preferences", emptyMap()) }.getOrNull() ?: return
        val providers = runCatching { json.parseToJsonElement(raw).jsonObject["providers"]?.jsonArray }.getOrNull()
            ?: return
        _providerDefaults.value = providers.mapNotNull { element ->
            val obj = element.jsonObject
            val agent = AgentKind.entries.firstOrNull { it.name == obj.string("agent") } ?: return@mapNotNull null
            obj["acpSupported"]?.jsonPrimitive?.booleanOrNull?.let { daemonAcpSupport[agent] = it }
            val lane = AgentLaneKind.entries.firstOrNull { it.name == obj.string("lane") }
                ?: agent.defaultLane()
            agent to AgentProviderDefaults(lane = lane)
        }.toMap()
        applyDaemonAcpSupport()
    }

    private fun applyDaemonAcpSupport() {
        if (daemonAcpSupport.isEmpty()) return
        _cliStatuses.value = _cliStatuses.value.map { status ->
            daemonAcpSupport[status.kind]?.let { status.copy(acpSupported = it) } ?: status
        }
    }

    private fun parseDaemonAgentStatus(element: kotlinx.serialization.json.JsonElement): AgentCliStatus? {
        val obj = element.jsonObject
        val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return null
        val kind = AgentKind.entries.firstOrNull { it.name == id } ?: return null
        val available = obj["available"]?.jsonPrimitive?.booleanOrNull
            ?: obj["available"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull()
            ?: false
        val ready = obj["ready"]?.jsonPrimitive?.booleanOrNull
            ?: obj["ready"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull()
            ?: false
        val version = obj["version"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        val issueTitle = obj["issue"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        return AgentCliStatus(
            kind = kind,
            // [AgentCliStatus.ready] is derived from binaryPath + issue; mirror daemon readiness.
            binaryPath = if (ready) kind.cliName else null,
            acpReady = obj["acpReady"]?.jsonPrimitive?.booleanOrNull == true,
            // A daemon that omits the field predates capability reporting. Assume only the
            // lanes it shipped with, so a newer GUI cannot offer a lane it cannot run.
            acpSupported = obj["acpSupported"]?.jsonPrimitive?.booleanOrNull
                ?: kind.acpSupportedWithoutDaemonMetadata,
            version = version,
            issue = when {
                issueTitle != null -> AgentCliIssue(
                    title = issueTitle,
                    detail = issueTitle,
                    blocksTasks = !ready,
                )
                available && !ready -> AgentCliIssue(
                    title = "${kind.label} unavailable on daemon",
                    detail = "Install or repair ${kind.cliName} where andyd is running.",
                    blocksTasks = true,
                )
                else -> null
            },
        )
    }

    private suspend fun callTool(name: String, arguments: Map<String, kotlinx.serialization.json.JsonElement>): String =
        withContext(Dispatchers.IO) {
            if (!socketPath.exists()) error("andyd socket missing: ${socketPath.absolutePath}")
            SocketChannel.open(StandardProtocolFamily.UNIX).use { channel ->
                channel.connect(UnixDomainSocketAddress.of(socketPath.toPath()))
                val reader = BufferedReader(Channels.newReader(channel, Charsets.UTF_8))
                val writer = BufferedWriter(Channels.newWriter(channel, Charsets.UTF_8))

                // Minimal initialize handshake
                val initId = idSeq.getAndIncrement()
                writer.write(
                    buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("id", initId)
                        put("method", "initialize")
                        put(
                            "params",
                            buildJsonObject {
                                put("protocolVersion", "2024-11-05")
                                put("capabilities", buildJsonObject {})
                                put(
                                    "clientInfo",
                                    buildJsonObject {
                                        put("name", "andy-gui")
                                        put("version", "1.0.0")
                                    },
                                )
                            },
                        )
                    }.toString(),
                )
                writer.write("\n")
                writer.flush()
                reader.readLine() // init result
                writer.write(
                    buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("method", "notifications/initialized")
                    }.toString(),
                )
                writer.write("\n")
                writer.flush()

                val callId = idSeq.getAndIncrement()
                writer.write(
                    buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("id", callId)
                        put("method", "tools/call")
                        put(
                            "params",
                            buildJsonObject {
                                put("name", name)
                                put("arguments", JsonObject(arguments))
                            },
                        )
                    }.toString(),
                )
                writer.write("\n")
                writer.flush()

                val line = reader.readLine() ?: error("no response for $name")
                val root = json.parseToJsonElement(line).jsonObject
                val error = root["error"]?.jsonObject
                if (error != null) {
                    error(error["message"]?.jsonPrimitive?.contentOrNull ?: error.toString())
                }
                val result = root["result"]?.jsonObject ?: return@use ""
                val content = result["content"]?.jsonArray ?: return@use result.toString()
                val text = content.firstOrNull()?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull
                    ?: content.toString()
                // MCP tools/call can succeed at the JSON-RPC layer while returning
                // isError=true (unknown tool, validation, etc.). Treat that as failure
                // so mark_read is not silently dropped against a stale andyd.
                if (result["isError"]?.jsonPrimitive?.booleanOrNull == true) {
                    error(text.ifBlank { "$name failed" })
                }
                text
            }
        }

    override suspend fun refreshProviderQuotas() {
        val raw = runCatching { callTool("settings.provider_quotas", emptyMap()) }.getOrNull() ?: return
        val quotas = runCatching { json.parseToJsonElement(raw).jsonObject["quotas"]?.jsonObject }.getOrNull() ?: return
        _providerQuotas.value = quotas.mapNotNull { (key, value) ->
            val kind = AgentKind.entries.firstOrNull { it.name == key } ?: return@mapNotNull null
            parseProviderQuota(value.jsonObject)?.let { kind to it }
        }.toMap()
    }

    private fun parseProviderQuota(obj: JsonObject): AgentProviderQuota? {
        val windows = obj["windows"]?.jsonArray?.mapNotNull { element ->
            val window = element.jsonObject
            val label = window.string("label")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            AgentQuotaWindow(
                label = label,
                remainingFraction = window["remainingFraction"]?.jsonPrimitive?.floatOrNull,
                resetAtMillis = window.long("resetAtMillis"),
                detail = window.string("detail"),
            )
        }.orEmpty()
        if (windows.isEmpty()) return null
        return AgentProviderQuota(
            windows = windows,
            updatedAtMillis = obj.long("updatedAtMillis") ?: System.currentTimeMillis(),
            source = AgentQuotaSource.entries.firstOrNull { it.name == obj.string("source") }
                ?: AgentQuotaSource.ProviderEvent,
            accountLabel = obj.string("accountLabel"),
            lifetimeTokens = obj.long("lifetimeTokens"),
            providerTokenDays = obj["providerTokenDays"]?.jsonArray
                ?.mapNotNull { it.jsonPrimitive.longOrNull }
                .orEmpty(),
        )
    }

    override fun setQuotaAccess(agent: AgentKind, enabled: Boolean) = Unit

    override fun openRouterApiKeyPresent(): Boolean = _openRouterKeyPresent.value

    override suspend fun setOpenRouterApiKey(key: String): CommandResult = runCatching {
        callTool(
            "settings.openrouter_key_set",
            mapOf("apiKey" to JsonPrimitive(key)),
        )
        _openRouterKeyPresent.value = true
        refreshComposerOptions()
        CommandResult.success("OpenRouter API key saved on this host")
    }.getOrElse { CommandResult.failure(it.message.orEmpty()) }

    override suspend fun clearOpenRouterApiKey(): CommandResult = runCatching {
        callTool("settings.openrouter_key_clear", emptyMap())
        _openRouterKeyPresent.value = false
        _providerQuotas.update { it - AgentKind.OpenRouter }
        refreshComposerOptions()
        CommandResult.success("OpenRouter API key cleared")
    }.getOrElse { CommandResult.failure(it.message.orEmpty()) }

    private fun refreshOpenRouterKeyStatus() {
        scope.launch {
            val raw = runCatching { callTool("settings.openrouter_key_status", emptyMap()) }.getOrNull() ?: return@launch
            val present = runCatching {
                json.parseToJsonElement(raw).jsonObject["present"]?.jsonPrimitive?.booleanOrNull
            }.getOrNull() == true
            _openRouterKeyPresent.value = present
        }
    }

    private fun normalizeProbeDirectory(directory: String?): String? {
        val probes = sshProbes
        return directory
            ?.takeIf { it.isNotBlank() }
            ?.let { path ->
                if (probes != null) path
                else runCatching { File(path).canonicalPath }.getOrElse { path }
            }
    }

    override fun skills(agent: AgentKind, directory: String?): StateFlow<List<AgentSkill>> {
        val probes = sshProbes
        val normalizedDirectory = normalizeProbeDirectory(directory)
        val skillScope = SkillScope(agent, normalizedDirectory)
        val flow = skillFlows.computeIfAbsent(skillScope) { MutableStateFlow(emptyList()) }
        if (loadedSkillScopes.add(skillScope)) {
            scope.launch(Dispatchers.IO) {
                flow.value = if (probes != null) {
                    runCatching { probes.discoverSkills(agent, normalizedDirectory) }.getOrDefault(emptyList())
                } else {
                    discoverAgentSkills(agent, normalizedDirectory)
                }
            }
        }
        return flow
    }

    override suspend fun loadSkills(agent: AgentKind, directory: String?): List<AgentSkill> {
        val probes = sshProbes
        val normalizedDirectory = normalizeProbeDirectory(directory)
        val skillScope = SkillScope(agent, normalizedDirectory)
        val flow = skillFlows.computeIfAbsent(skillScope) { MutableStateFlow(emptyList()) }
        loadedSkillScopes.add(skillScope)
        val discovered = withContext(Dispatchers.IO) {
            if (probes != null) {
                runCatching { probes.discoverSkills(agent, normalizedDirectory) }.getOrDefault(emptyList())
            } else {
                discoverAgentSkills(agent, normalizedDirectory)
            }
        }
        flow.value = discovered
        return discovered
    }

    override fun knownSkillNames(directory: String?): StateFlow<Set<String>> {
        val probes = sshProbes
        val normalizedDirectory = normalizeProbeDirectory(directory)
        val skillScope = KnownSkillScope(normalizedDirectory)
        val flow = knownSkillNameFlows.computeIfAbsent(skillScope) { MutableStateFlow(emptySet()) }
        if (loadedKnownSkillScopes.add(skillScope)) {
            scope.launch(Dispatchers.IO) {
                flow.value = if (probes != null) {
                    runCatching { probes.knownSkillNames(normalizedDirectory) }.getOrDefault(emptySet())
                } else {
                    discoverKnownAgentSkillNames(normalizedDirectory)
                }
            }
        }
        return flow
    }

    override fun refreshSkills(agent: AgentKind, directory: String?) {
        val probes = sshProbes
        val normalizedDirectory = normalizeProbeDirectory(directory)
        val skillScope = SkillScope(agent, normalizedDirectory)
        val flow = skillFlows.computeIfAbsent(skillScope) { MutableStateFlow(emptyList()) }
        loadedSkillScopes.add(skillScope)
        scope.launch(Dispatchers.IO) {
            if (probes != null) {
                flow.value = runCatching { probes.discoverSkills(agent, normalizedDirectory) }.getOrDefault(emptyList())
                knownSkillNameFlows[KnownSkillScope(normalizedDirectory)]?.value =
                    runCatching { probes.knownSkillNames(normalizedDirectory) }.getOrDefault(emptySet())
            } else {
                flow.value = discoverAgentSkills(agent, normalizedDirectory)
                knownSkillNameFlows[KnownSkillScope(normalizedDirectory)]?.value =
                    discoverKnownAgentSkillNames(normalizedDirectory)
            }
        }
    }

    override fun slashCommands(agent: AgentKind, directory: String?) = MutableStateFlow(emptyList<AgentSlashCommand>())

    override fun refreshSlashCommands(agent: AgentKind, directory: String?) = Unit

    override suspend fun createAndStart(draft: AgentTaskDraft): AgentTask {
        return withRemoteAttachments(draft.attachments) { remoteAttachments ->
            val raw = callTool(
                "chat.start",
                buildMap {
                    put("prompt", JsonPrimitive(draft.prompt))
                    put("agent", JsonPrimitive(draft.agent.name))
                    put("title", JsonPrimitive(draft.title))
                    draft.projectId?.let { put("projectId", JsonPrimitive(it)) }
                    draft.directory?.let { put("directory", JsonPrimitive(it)) }
                    put("useWorktree", JsonPrimitive(draft.useWorktree))
                    draft.existingWorktreePath?.takeIf { it.isNotBlank() }?.let {
                        put("existingWorktreePath", JsonPrimitive(it))
                    }
                    draft.baseWorktreeTaskId?.let { put("baseWorktreeTaskId", JsonPrimitive(it)) }
                    draft.baseRef?.takeIf { it.isNotBlank() }?.let { put("baseRef", JsonPrimitive(it)) }
                    put("attachAndyMcp", JsonPrimitive(draft.attachAndyMcp))
                    put("autonomy", JsonPrimitive(draft.autonomy.name))
                    draft.model?.takeIf { it.isNotBlank() }?.let { put("model", JsonPrimitive(it)) }
                    if (draft.imagePaths.isNotEmpty()) {
                        put("imagePaths", JsonArray(draft.imagePaths.map { JsonPrimitive(it) }))
                    }
                    if (remoteAttachments.isNotEmpty()) {
                        put("attachments", JsonArray(remoteAttachments.map { it.toJsonObject() }))
                    }
                    // Managed evidence bundle ids only (§4) — never a local filesystem path.
                    if (draft.contextBundleIds.isNotEmpty()) {
                        put("contextBundleIds", JsonArray(draft.contextBundleIds.map { JsonPrimitive(it) }))
                    }
                    draft.provenance?.let { put("provenance", it.toJsonObject()) }
                    draft.lane?.let { put("lane", JsonPrimitive(it.name)) }
                    draft.vendorSessionId?.takeIf { it.isNotBlank() }?.let {
                        put("vendorSessionId", JsonPrimitive(it))
                    }
                },
            )
            refreshTasks()
            val id = runCatching {
                json.parseToJsonElement(raw).jsonObject["id"]?.jsonPrimitive?.content
            }.getOrNull()
            val listed = id?.let { taskId -> _tasks.value.firstOrNull { it.id == taskId } }
            if (listed != null) return@withRemoteAttachments listed
            val fallback = AgentTask(
                id = id ?: UUID.randomUUID().toString(),
                title = draft.title,
                prompt = draft.prompt,
                agent = draft.agent,
                projectId = draft.projectId,
                cwd = draft.directory,
                attachAndyMcp = draft.attachAndyMcp,
                lane = draft.lane ?: draft.agent.defaultLane(),
                status = app.andy.model.AgentStatus.Working,
                createdAtMillis = System.currentTimeMillis(),
            )
            _tasks.value = _tasks.value + fallback
            fallback
        }
    }

    override fun stop(taskId: String) {
        scope.launch { callTool("chat.stop", mapOf("taskId" to JsonPrimitive(taskId))) }
    }

    override fun completeWorkflowRun(taskId: String) = Unit
    override suspend fun retry(taskId: String) = Unit

    override fun setProviderLane(agent: AgentKind, lane: AgentLaneKind) {
        scope.launch {
            runCatching {
                callTool(
                    "chat.set_provider_lane",
                    mapOf("agent" to JsonPrimitive(agent.name), "lane" to JsonPrimitive(lane.name)),
                )
            }
            refreshProviderDefaults()
        }
    }

    override fun resume(
        taskId: String,
        followUp: String,
        imagePaths: List<String>,
        skills: List<AgentSkill>,
        contextBundleIds: List<String>,
        provenance: app.andy.model.AgentContextualProvenance?,
        attachments: List<app.andy.model.AgentAttachment>,
    ) {
        scope.launch {
            resumePrepared(taskId, followUp, imagePaths, skills, contextBundleIds, provenance, attachments)
                .onFailure { error ->
                    patchTask(taskId) { it.copy(errorMessage = error.message) }
                    System.err.println("andy: chat.resume attachment upload failed for $taskId: ${error.message}")
                }
        }
    }

    override suspend fun resumePrepared(
        taskId: String,
        followUp: String,
        imagePaths: List<String>,
        skills: List<AgentSkill>,
        contextBundleIds: List<String>,
        provenance: app.andy.model.AgentContextualProvenance?,
        attachments: List<app.andy.model.AgentAttachment>,
    ): Result<Unit> = runCatching {
        withRemoteAttachments(attachments) { remotes ->
            callTool(
                "chat.resume",
                buildMap {
                    put("taskId", JsonPrimitive(taskId))
                    put("followUp", JsonPrimitive(followUp))
                    if (imagePaths.isNotEmpty()) {
                        put("imagePaths", JsonArray(imagePaths.map { JsonPrimitive(it) }))
                    }
                    if (remotes.isNotEmpty()) {
                        put("attachments", JsonArray(remotes.map { it.toJsonObject() }))
                    }
                    // Managed evidence bundle ids only (§4) — never a local filesystem path.
                    if (contextBundleIds.isNotEmpty()) {
                        put("contextBundleIds", JsonArray(contextBundleIds.map { JsonPrimitive(it) }))
                    }
                },
            )
        }
    }.map { }

    override fun reattachSession(taskId: String) {
        localBridge?.reattachSession(taskId)
    }

    override fun canReattachSession(taskId: String): Boolean =
        localBridge?.canReattachSession(taskId) == true

    override val terminalSessionsRevision: StateFlow<Long>
        get() = localBridge?.terminalSessionsRevision ?: super.terminalSessionsRevision

    override fun isTerminalLive(taskId: String): Boolean =
        localBridge?.isTerminalLive(taskId) == true

    override fun sessionRootPid(taskId: String): Long? =
        localBridge?.sessionRootPid(taskId)

    override fun isLaneLive(taskId: String): Boolean =
        localBridge?.isLaneLive(taskId) == true

    override fun isViewing(taskId: String): Boolean =
        appForeground && (clientViewingTaskId.get() == taskId || localBridge?.isChatOpen(taskId) == true)

    override fun setAppForeground(foreground: Boolean) {
        if (appForeground == foreground) return
        appForeground = foreground
        localBridge?.setAppForeground(foreground)
        publishAppForeground()
        if (foreground) clientViewingTaskId.get()?.let(::markRead)
    }

    /**
     * Pushes window focus to the daemon, which owns unread. Sends are serialized and always
     * carry the *current* state rather than the value captured at call time, so a burst of
     * transitions converges on the latest one instead of racing. Older andyd builds without
     * the tool simply keep the previous (always-foreground) behaviour.
     */
    private fun publishAppForeground() {
        scope.launch {
            appFocusRpcMutex.withLock {
                val desired = appForeground
                if (lastSentAppForeground == desired) return@withLock
                val sent = runCatching {
                    callTool("chat.set_app_focus", mapOf("focused" to JsonPrimitive(desired)))
                }.isSuccess
                if (sent) lastSentAppForeground = desired
            }
        }
    }

    override fun respondToUserInput(taskId: String, requestId: String, answers: Map<String, String>) {
        scope.launch {
            callTool(
                "chat.respond",
                mapOf(
                    "taskId" to JsonPrimitive(taskId),
                    "requestId" to JsonPrimitive(requestId),
                    "answers" to JsonObject(answers.mapValues { JsonPrimitive(it.value) }),
                ),
            )
        }
    }

    override fun setAcpSessionMode(taskId: String, modeId: String) {
        scope.launch {
            callTool(
                "chat.set_mode",
                mapOf(
                    "taskId" to JsonPrimitive(taskId),
                    "modeId" to JsonPrimitive(modeId),
                ),
            )
        }
    }

    override fun queueFollowUp(
        taskId: String,
        followUp: String,
        imagePaths: List<String>,
        skills: List<AgentSkill>,
        contextBundleIds: List<String>,
        provenance: app.andy.model.AgentContextualProvenance?,
        attachments: List<app.andy.model.AgentAttachment>,
    ) {
        scope.launch {
            queueFollowUpPrepared(taskId, followUp, imagePaths, skills, contextBundleIds, provenance, attachments)
                .onFailure { error ->
                    patchTask(taskId) { it.copy(errorMessage = error.message) }
                    System.err.println("andy: chat.queue_follow_up attachment upload failed for $taskId: ${error.message}")
                }
        }
    }

    override suspend fun queueFollowUpPrepared(
        taskId: String,
        followUp: String,
        imagePaths: List<String>,
        skills: List<AgentSkill>,
        contextBundleIds: List<String>,
        provenance: app.andy.model.AgentContextualProvenance?,
        attachments: List<app.andy.model.AgentAttachment>,
    ): Result<Unit> = runCatching {
        withRemoteAttachments(attachments) { remotes ->
            callTool(
                "chat.queue_follow_up",
                buildMap {
                    put("taskId", JsonPrimitive(taskId))
                    put("followUp", JsonPrimitive(followUp))
                    if (imagePaths.isNotEmpty()) {
                        put("imagePaths", JsonArray(imagePaths.map { JsonPrimitive(it) }))
                    }
                    if (remotes.isNotEmpty()) {
                        put("attachments", JsonArray(remotes.map { it.toJsonObject() }))
                    }
                    if (contextBundleIds.isNotEmpty()) {
                        put("contextBundleIds", JsonArray(contextBundleIds.map { JsonPrimitive(it) }))
                    }
                },
            )
        }
    }.map { }

    /**
     * Streams each local staged attachment to the daemon and returns remote descriptors.
     * Never forwards GUI-local staging ids — those cannot be materialized on andyd.
     * Locals are retained until the chat mutation succeeds.
     */
    private suspend fun uploadAttachmentsForRemote(
        attachments: List<AgentAttachment>,
    ): RemoteAttachmentUploadResult {
        if (attachments.isEmpty()) return RemoteAttachmentUploadResult(emptyList(), emptyList())
        return uploadLocalAttachmentsToRemote(
            attachments = attachments,
            readChunk = { id, offset, max -> localAttachments.readStagedChunk(id, offset, max) },
            callTool = { name, args -> callTool(name, args) },
        )
    }

    /**
     * Uploads locals → runs [block] with remote descriptors → discards locals on success,
     * or cancels every remote staging id created by this attempt on failure.
     */
    private suspend fun <T> withRemoteAttachments(
        attachments: List<AgentAttachment>,
        block: suspend (remotes: List<AgentAttachment>) -> T,
    ): T {
        val upload = uploadAttachmentsForRemote(attachments)
        return try {
            val result = block(upload.remotes)
            discardLocalsAfterMutationSuccess(upload.localIds) { id -> localAttachments.discardStaged(id) }
            result
        } catch (error: Exception) {
            cleanupRemoteAttachmentsAfterMutationFailure(upload.remotes) { name, args -> callTool(name, args) }
            throw error
        }
    }

    override fun removeQueuedFollowUp(taskId: String, queueIndex: Int) {
        scope.launch {
            callTool(
                "chat.remove_queued_follow_up",
                mapOf(
                    "taskId" to JsonPrimitive(taskId),
                    "queueIndex" to JsonPrimitive(queueIndex),
                ),
            )
        }
    }

    override fun sendQueuedFollowUp(taskId: String, queueIndex: Int) {
        scope.launch {
            callTool(
                "chat.send_queued_follow_up",
                mapOf(
                    "taskId" to JsonPrimitive(taskId),
                    "queueIndex" to JsonPrimitive(queueIndex),
                ),
            )
        }
    }

    override fun sendNextQueuedFollowUp(taskId: String) {
        scope.launch { callTool("chat.send_next_queued_follow_up", mapOf("taskId" to JsonPrimitive(taskId))) }
    }

    override fun updateGoal(taskId: String, goal: String?) = Unit

    override fun updatePlanMode(taskId: String, planMode: Boolean) {
        scope.launch {
            callTool(
                "chat.update_plan_mode",
                mapOf(
                    "taskId" to JsonPrimitive(taskId),
                    "planMode" to JsonPrimitive(planMode),
                ),
            )
        }
    }
    override suspend fun delete(taskId: String, removeWorktree: Boolean, force: Boolean): WorktreeDeleteOutcome {
        val result = callTool(
            "chat.delete",
            mapOf(
                "taskId" to JsonPrimitive(taskId),
                "removeWorktree" to JsonPrimitive(removeWorktree),
                "force" to JsonPrimitive(force),
            ),
        )
        parseBlockedByChildren(result)?.let { return it }
        // The daemon has confirmed deletion. Publish it immediately rather than blocking the
        // interaction on two follow-up RPCs (composer options + the full chat list).
        locallyDeletedTaskIds += taskId
        _tasks.value = _tasks.value.mapNotNull { task ->
            when {
                task.id == taskId -> null
                else -> task.copy(
                    parentWorktreeTaskId = task.parentWorktreeTaskId.takeUnless { it == taskId },
                    parentChatTaskId = task.parentChatTaskId.takeUnless { it == taskId },
                )
            }
        }
        scope.launch { runCatching { refreshTasks() } }
        return WorktreeDeleteOutcome.Deleted
    }

    override fun markRead(taskId: String) {
        val task = _tasks.value.firstOrNull { it.id == taskId } ?: return
        // Skip only once the daemon list agrees the chat is read (id dropped from
        // clientReadTaskIds). A local ack alone must still RPC — otherwise quit/restart
        // reloads unread=true from andyd.
        if (!task.unread && taskId !in clientReadTaskIds) return
        acknowledgeRead(taskId)
        callTaskMutation("chat.mark_read", taskId) { daemonAckedReadTaskIds += taskId }
    }

    override fun markUnread(taskId: String) {
        val task = _tasks.value.firstOrNull { it.id == taskId } ?: return
        if (task.unread) return
        // A deliberate unread supersedes any in-flight read ack for the same chat.
        clientReadTaskIds -= taskId
        daemonAckedReadTaskIds -= taskId
        patchTask(taskId) { it.copy(unread = true) }
        callTaskMutation("chat.mark_unread", taskId)
    }

    override fun setChatViewing(taskId: String?, viewing: Boolean) {
        when {
            taskId == null -> {
                clientViewingTaskId.set(null)
                _viewingTaskId.value = null
            }
            viewing -> {
                clientViewingTaskId.set(taskId)
                _viewingTaskId.value = taskId
            }
            clientViewingTaskId.get() == taskId -> {
                clientViewingTaskId.set(null)
                _viewingTaskId.value = null
            }
        }
        localBridge?.setChatViewing(taskId, viewing)
        // Persist read on the daemon. Local acknowledge alone is wiped on GUI restart;
        // chat.set_viewing may also mark read, but older andyd builds only track viewing.
        if (viewing && taskId != null) {
            markRead(taskId)
        }
        scope.launch {
            runCatching {
                callTool(
                    "chat.set_viewing",
                    buildMap {
                        put("viewing", JsonPrimitive(viewing))
                        if (taskId != null) put("taskId", JsonPrimitive(taskId))
                    },
                )
            }
        }
    }

    override fun releaseTerminalViewer(taskId: String) {
        localBridge?.releaseTerminalViewer(taskId)
    }

    override fun archive(taskId: String) {
        val task = _tasks.value.firstOrNull { it.id == taskId } ?: return
        if (task.archived || task.isActive) return
        patchTask(taskId) { it.copy(archived = true, unread = false) }
        callTaskMutation("chat.archive", taskId)
    }

    override fun unarchive(taskId: String) {
        val task = _tasks.value.firstOrNull { it.id == taskId } ?: return
        if (!task.archived) return
        patchTask(taskId) { it.copy(archived = false) }
        callTaskMutation("chat.unarchive", taskId)
    }
    override fun events(taskId: String): StateFlow<List<AgentEvent>> {
        val task = _tasks.value.firstOrNull { it.id == taskId }
        if (task != null && task.lane != AgentLaneKind.Acp) return emptyEvents
        val flow = eventFlows.computeIfAbsent(taskId) {
            MutableStateFlow(localTranscriptStore.load(taskId))
        }
        if (eventLoads.add(taskId)) {
            scope.launch {
                try {
                    do {
                        runCatching {
                            val raw = callTool("chat.events", mapOf("taskId" to JsonPrimitive(taskId)))
                            val parsed = json.parseToJsonElement(raw).jsonArray.mapNotNull(::parseRemoteEvent)
                            if (parsed.isNotEmpty()) {
                                flow.value = parsed
                            }
                        }
                        delay(500)
                    } while (isActive && shouldPollRemoteAcpEvents(_tasks.value.firstOrNull { it.id == taskId }))
                } finally {
                    eventLoads.remove(taskId)
                }
            }
        }
        return flow
    }

    override fun searchTranscripts(query: String): Flow<TranscriptSearchHit> = flow {
        if (query.trim().length < 2) return@flow
        // Remote transcripts live on the host that owns andyd; delegate so the search sees the
        // authoritative index instead of the GUI machine's (empty) local artifact directory.
        val raw = runCatching {
            callTool("chat.search", mapOf("query" to JsonPrimitive(query)))
        }.getOrNull() ?: return@flow
        val hits = runCatching { json.parseToJsonElement(raw).jsonArray }.getOrNull() ?: return@flow
        for (element in hits) {
            val obj = element as? JsonObject ?: continue
            val taskId = obj.string("taskId") ?: continue
            emit(
                TranscriptSearchHit(
                    taskId = taskId,
                    projectId = obj.string("projectId")?.takeIf { it.isNotBlank() },
                    title = obj.string("title").orEmpty(),
                    projectName = obj.string("projectName")?.takeIf { it.isNotBlank() },
                    snippet = obj.string("snippet").orEmpty(),
                    atMillis = obj.long("atMillis") ?: 0L,
                ),
            )
        }
    }.flowOn(Dispatchers.IO)

    override fun interactiveResumeCommand(taskId: String): String? =
        "tmux -L andy attach -t ${TmuxAndy.sessionName(taskId)}"

    override fun providerAppContinuationLabel(taskId: String): String? {
        val task = _tasks.value.firstOrNull { it.id == taskId } ?: return null
        return task.providerDesktopContinuation(isMacOs())?.providerLabel
    }

    override suspend fun openInProviderApp(taskId: String): CommandResult = withContext(Dispatchers.IO) {
        val task = _tasks.value.firstOrNull { it.id == taskId }
            ?: return@withContext CommandResult.failure("task not found")
        val continuation = task.providerDesktopContinuation(isMacOs())
            ?: return@withContext CommandResult.failure("${task.agent.label} does not support direct desktop continuation")
        runCatching {
            val process = ProcessBuilder("open", continuation.uri)
                .redirectErrorStream(true)
                .start()
            if (!process.waitFor(10, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                return@runCatching CommandResult.failure("Timed out opening Codex")
            }
            if (process.exitValue() == 0) CommandResult.success("opened Codex")
            else CommandResult.failure(process.inputStream.bufferedReader().readText().trim())
        }.getOrElse { CommandResult.failure(it.message ?: "failed to open Codex") }
    }

    override suspend fun openInTerminal(taskId: String): CommandResult = withContext(Dispatchers.IO) {
        val cmd = interactiveResumeCommand(taskId) ?: return@withContext CommandResult.failure("missing task")
        runCatching {
            ProcessBuilder("/bin/sh", "-c", cmd).start()
            CommandResult.success("attached")
        }.getOrElse { CommandResult.failure(it.message ?: "failed") }
    }

    override suspend fun openProviderLogin(agent: AgentKind): CommandResult = withContext(Dispatchers.IO) {
        val raw = runCatching {
            callTool(
                "chat.provider_login",
                mapOf("agent" to JsonPrimitive(agent.name)),
            )
        }.getOrElse { return@withContext CommandResult.failure(it.message ?: "provider login failed") }
        val obj = runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull()
        val opened = obj?.get("opened")?.jsonPrimitive?.booleanOrNull == true
        val command = obj?.get("command")?.jsonPrimitive?.contentOrNull
            ?: providerLoginCommand(agent)
        val message = obj?.get("message")?.jsonPrimitive?.contentOrNull
        when {
            opened -> CommandResult.success(message ?: "opened login terminal on host")
            else -> CommandResult.failure(
                message ?: "Could not open host terminal — copy and run: $command",
            )
        }
    }

    private fun isMacOs(): Boolean =
        System.getProperty("os.name").orEmpty().contains("mac", ignoreCase = true)

    override suspend fun openSkill(path: String): CommandResult = CommandResult.failure("not available in client mode")
    override suspend fun worktreeDiffSummary(taskId: String): String? = null
    override suspend fun changeSummary(taskId: String): AgentChangeSummary? = null
    override suspend fun fileDiff(taskId: String, relativePath: String): AgentFileDiff? = null
    override suspend fun undoFileChanges(
        taskId: String,
        batchId: String,
        groupedBatchIds: List<String>,
    ) = CommandResult.failure("not available in client mode")
    override suspend fun undoChangeSnapshot(taskId: String, snapshot: AgentThreadChangeSnapshot) =
        CommandResult.failure("not available in client mode")
    override suspend fun refreshCliStatuses() {
        // composer_options only reads andyd's cached probe results. Force a re-locate
        // first so a CLI installed after the daemon started shows up without restart.
        runCatching { callTool("chat.refresh_providers", emptyMap()) }
        refreshComposerOptions()
    }
    override suspend fun isGitRepo(dir: String): Boolean = withContext(Dispatchers.IO) {
        val probes = sshProbes
        if (probes != null) probes.isGitRepo(dir) else localWorktrees.isGitRepo(dir)
    }
    override suspend fun currentBranch(dir: String): String? = withContext(Dispatchers.IO) {
        val probes = sshProbes
        if (probes != null) probes.currentBranch(dir) else localWorktrees.currentBranch(dir)
    }
    override suspend fun listLocalBranches(dir: String): List<GitBranchInfo> = withContext(Dispatchers.IO) {
        val probes = sshProbes
        if (probes != null) probes.listLocalBranches(dir) else localWorktrees.listLocalBranches(dir)
    }
    override suspend fun workingTreeStatus(dir: String): WorkingTreeStatus? = withContext(Dispatchers.IO) {
        val probes = sshProbes
        if (probes != null) probes.workingTreeStatus(dir) else localWorktrees.workingTreeStatus(dir)
    }
    override suspend fun checkoutBranch(dir: String, branch: String): CommandResult = withContext(Dispatchers.IO) {
        val probes = sshProbes
        if (probes != null) {
            probes.checkoutBranch(dir, branch)
        } else {
            localWorktrees.checkoutBranch(dir, branch).fold(
                onSuccess = { CommandResult.success() },
                onFailure = { CommandResult.failure(it.message.orEmpty()) },
            )
        }
    }
    override suspend fun createAndCheckoutBranch(dir: String, branch: String): CommandResult =
        withContext(Dispatchers.IO) {
            val probes = sshProbes
            if (probes != null) {
                probes.createAndCheckoutBranch(dir, branch)
            } else {
                localWorktrees.createAndCheckoutBranch(dir, branch).fold(
                    onSuccess = { CommandResult.success() },
                    onFailure = { CommandResult.failure(it.message.orEmpty()) },
                )
            }
        }
    override suspend fun worktreeBaseOptions(originDir: String): List<WorktreeBaseOption> {
        val tracked = _tasks.value.filter { task ->
            task.originDir == originDir &&
                !task.archived &&
                task.branchName != null &&
                task.worktreePath != null
        }.map { task ->
            WorktreeBaseOption(
                taskId = task.id,
                title = task.title.ifBlank { task.id },
                branch = task.branchName!!,
                path = task.worktreePath!!,
            )
        }
        val probes = sshProbes
        if (probes != null) {
            return probes.worktreeBaseOptions(originDir, tracked)
        }
        val onDiskPaths = withContext(Dispatchers.IO) {
            localWorktrees.listAll(originDir).mapTo(linkedSetOf()) { canonicalPath(it.path) }
        }
        return tracked.filter { canonicalPath(it.path) in onDiskPaths }
    }
    override suspend fun worktreeTree(originDir: String): List<WorktreeNode> {
        val probes = sshProbes
        if (probes != null) {
            val onDisk = probes.worktreeTree(originDir)
            val trackedByPath = _tasks.value
                .filter { it.originDir == originDir && it.worktreePath != null }
                .groupBy { it.worktreePath!! }
                .mapValues { (_, group) ->
                    group.firstOrNull { it.ownsWorktree }
                        ?: group.minByOrNull { it.createdAtMillis }
                        ?: group.first()
                }
            return onDisk.map { info ->
                val task = trackedByPath[info.path]
                WorktreeNode(
                    path = info.path,
                    branch = info.branch,
                    isMain = info.isMain,
                    taskId = task?.id,
                    taskTitle = task?.title,
                    parentTaskId = task?.parentWorktreeTaskId,
                    tracked = task != null,
                )
            }
        }
        val onDisk = withContext(Dispatchers.IO) { localWorktrees.listAll(originDir) }
        val trackedByPath = _tasks.value
            .filter { it.originDir == originDir && it.worktreePath != null }
            .groupBy { canonicalPath(it.worktreePath!!) }
            .mapValues { (_, group) ->
                group.firstOrNull { it.ownsWorktree }
                    ?: group.minByOrNull { it.createdAtMillis }
                    ?: group.first()
            }
        return onDisk.map { info ->
            val task = trackedByPath[canonicalPath(info.path)]
            WorktreeNode(
                path = info.path,
                branch = info.branch,
                isMain = info.isMain,
                taskId = task?.id,
                taskTitle = task?.title,
                parentTaskId = task?.parentWorktreeTaskId?.takeIf { pid ->
                    onDisk.any { trackedByPath[canonicalPath(it.path)]?.id == pid }
                },
                tracked = task != null,
            )
        }
    }
    override fun mergeCommand(targetDir: String, branch: String): String =
        localWorktrees.mergeCommand(targetDir, branch)

    override suspend fun mergeBranch(
        targetDir: String,
        branch: String,
        sourceWorktreePath: String?,
    ): WorktreeMergeOutcome =
        withContext(Dispatchers.IO) { localWorktrees.merge(targetDir, branch, sourceWorktreePath) }

    override suspend fun abortMerge(targetDir: String): Result<Unit> =
        withContext(Dispatchers.IO) { localWorktrees.abortMerge(targetDir) }

    private fun canonicalPath(path: String): String =
        runCatching { File(path).canonicalPath }.getOrElse { path }

    private fun parseBlockedByChildren(raw: String): WorktreeDeleteOutcome.BlockedByChildren? {
        val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return null
        if (obj["blockedByChildren"]?.jsonPrimitive?.booleanOrNull != true) return null
        val children = obj["children"]?.jsonArray.orEmpty().mapNotNull { element ->
            val child = element as? JsonObject ?: return@mapNotNull null
            WorktreeBaseOption(
                taskId = child["taskId"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null,
                title = child["title"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                branch = child["branch"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                path = child["path"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            )
        }
        return WorktreeDeleteOutcome.BlockedByChildren(children)
    }

    // ProjectWorkflowService — minimal remote stubs
    override suspend fun projectContextDir(projectId: String): String? = null
    override suspend fun ensureProject(projectId: String) {
        if (projectId in _projects.value) return
        _projects.update { it + (projectId to ProjectWorkflowState(projectId)) }
    }
    override suspend fun updateScratchpad(projectId: String, text: String) = Unit
    override suspend fun updateProfile(projectId: String, kind: ProjectTaskKind, profile: ProjectAgentProfile) = Unit
    override suspend fun saveSpec(draft: ProjectSpecDraft): String {
        val raw = callTool(
            "workflow.save_spec",
            buildMap {
                put("projectId", JsonPrimitive(draft.projectId))
                put("title", JsonPrimitive(draft.title))
                put("brief", JsonPrimitive(draft.brief))
                draft.taskId?.let { put("taskId", JsonPrimitive(it)) }
                put("agent", JsonPrimitive(draft.profile.agent.name))
                draft.profile.model?.let { put("model", JsonPrimitive(it)) }
                put("includeScratchpad", JsonPrimitive(draft.includeScratchpad))
                put("grillMeEnabled", JsonPrimitive(draft.grillMeEnabled))
            },
        )
        return runCatching {
            json.parseToJsonElement(raw).jsonObject["taskId"]?.jsonPrimitive?.content
        }.getOrNull() ?: draft.taskId ?: error("saveSpec returned no task id: $raw")
    }
    override suspend fun runSpec(taskId: String, revisionRequest: String?) {
        callTool(
            "workflow.run_spec",
            buildMap {
                put("taskId", JsonPrimitive(taskId))
                revisionRequest?.let { put("revisionRequest", JsonPrimitive(it)) }
            },
        )
    }

    override suspend fun saveBuildPair(draft: ProjectBuildPairDraft): String =
        error("saveBuildPair via MCP not yet wired")

    override suspend fun startBuildPair(buildTaskId: String) {
        callTool("workflow.start_build", mapOf("buildTaskId" to JsonPrimitive(buildTaskId)))
    }

    override fun pauseBuildPair(buildTaskId: String) = Unit
    override fun stopBuildPair(buildTaskId: String) = Unit
    override suspend fun resumeBuildPair(buildTaskId: String) = Unit
    override suspend fun startRecoveryFollowUp(
        buildTaskId: String,
        followUp: String,
        imagePaths: List<String>,
    ): String? = null

    override suspend fun startRecoveryReview(buildTaskId: String): String? = null
    override suspend fun deleteTask(taskId: String, cascade: Boolean) = Unit
    override suspend fun deleteProject(projectId: String) = Unit

    override suspend fun create(draft: AutomationDraft, arm: Boolean): Automation {
        val raw = callTool("automation.create", draft.toMcpArgs())
        val created = json.decodeFromString(Automation.serializer(), raw)
        if (arm) resume(created.id)
        refreshAutomations()
        return _automations.value.firstOrNull { it.id == created.id } ?: created
    }

    override suspend fun update(id: String, draft: AutomationDraft): Automation {
        val raw = callTool("automation.update", draft.toMcpArgs() + ("id" to JsonPrimitive(id)))
        refreshAutomations()
        return runCatching { json.decodeFromString(Automation.serializer(), raw) }.getOrNull()
            ?: _automations.value.firstOrNull { it.id == id }
            ?: error("Automation $id not found")
    }

    override suspend fun pause(id: String, reason: String?) {
        callTool("automation.pause", mapOf("id" to JsonPrimitive(id)))
        refreshAutomations()
    }

    override suspend fun resume(id: String) {
        callTool("automation.resume", mapOf("id" to JsonPrimitive(id)))
        refreshAutomations()
    }

    override suspend fun delete(id: String) {
        callTool("automation.delete", mapOf("id" to JsonPrimitive(id)))
        refreshAutomations()
    }

    override suspend fun runNow(id: String): Automation {
        val raw = callTool("automation.run", mapOf("id" to JsonPrimitive(id)))
        refreshAutomations()
        return runCatching { json.decodeFromString(Automation.serializer(), raw) }.getOrNull()
            ?: _automations.value.firstOrNull { it.id == id }
            ?: error("Automation $id not found")
    }
}

private fun AutomationDraft.toMcpArgs(): Map<String, JsonPrimitive> = buildMap {
    put("title", JsonPrimitive(title))
    put("prompt", JsonPrimitive(prompt))
    put("projectId", JsonPrimitive(projectId))
    put("mode", JsonPrimitive(mode.name))
    put("timeZone", JsonPrimitive(timeZone))
    put("runHour", JsonPrimitive(runHour))
    put("runMinute", JsonPrimitive(runMinute))
    put("stopWhen", JsonPrimitive(stopWhen))
    put("failurePolicy", JsonPrimitive(failurePolicy.name))
    put("maxIterations", JsonPrimitive(maxIterations.name))
    put("notify", JsonPrimitive(notify.name))
    put("useWorktree", JsonPrimitive(useWorktree))
    put("cleanupWorktree", JsonPrimitive(cleanupWorktree))
    heartbeatTaskId?.let { put("heartbeatTaskId", JsonPrimitive(it)) }
    put("agent", JsonPrimitive(launch.agent))
    launch.model?.let { put("model", JsonPrimitive(it)) }
    launch.reasoningEffort?.let { put("reasoningEffort", JsonPrimitive(it)) }
    put("autonomy", JsonPrimitive(launch.autonomy))
    launch.directory?.let { put("directory", JsonPrimitive(it)) }
    when (val item = schedule) {
        app.andy.model.AutomationSchedule.Manual -> put("schedule", JsonPrimitive("manual"))
        is app.andy.model.AutomationSchedule.Once -> {
            put("schedule", JsonPrimitive("once"))
            put("onceAtMillis", JsonPrimitive(item.atMillis))
        }
        app.andy.model.AutomationSchedule.Hourly -> put("schedule", JsonPrimitive("hourly"))
        app.andy.model.AutomationSchedule.Daily -> put("schedule", JsonPrimitive("daily"))
        app.andy.model.AutomationSchedule.Weekdays -> put("schedule", JsonPrimitive("weekdays"))
        is app.andy.model.AutomationSchedule.Weekly -> {
            put("schedule", JsonPrimitive("weekly"))
            put("weeklyDayOfWeek", JsonPrimitive(item.dayOfWeek))
        }
        is app.andy.model.AutomationSchedule.Interval -> {
            put("schedule", JsonPrimitive("interval"))
            put("intervalEvery", JsonPrimitive(item.every))
            put("intervalUnit", JsonPrimitive(item.unit.name))
        }
        is app.andy.model.AutomationSchedule.Cron -> {
            put("schedule", JsonPrimitive("cron"))
            put("cron", JsonPrimitive(item.expression))
        }
    }
}

/** GUI-only fallback when a newer build knows about a provider the running `andyd` does not. */
fun statusForDaemonUnknownAgent(kind: AgentKind, local: AgentCliStatus?): AgentCliStatus {
    // The running daemon does not know this provider at all, so it cannot run any lane
    // (ACP included) until it is restarted on a build that does.
    if (local?.available == true) {
        return AgentCliStatus(
            kind = kind,
            version = local.version,
            acpSupported = false,
            issue = AgentCliIssue(
                title = "Restart andyd",
                detail = "${kind.label} is installed at ${local.binaryPath}, but the running andyd predates it. Restart with ./gradlew runAndyd.",
                blocksTasks = true,
            ),
        )
    }
    return AgentCliStatus(kind = kind, acpSupported = false)
}

/** Keep polling daemon ACP transcripts while a chat is live or still launching on andyd. */
internal fun shouldPollRemoteAcpEvents(task: AgentTask?): Boolean {
    if (task == null) return false
    if (task.isActive) return true
    // createAndStart clears status until the daemon promotes Working — must not stop after one empty poll.
    return task.status == null && task.finishedAtMillis == null
}
