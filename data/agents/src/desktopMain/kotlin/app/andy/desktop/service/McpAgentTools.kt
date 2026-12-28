package app.andy.desktop.service

import app.andy.desktop.service.agents.DesktopAgentRunService
import app.andy.desktop.service.agents.AgentWorkflowArtifacts
import app.andy.desktop.service.agents.appendAgentStatus
import app.andy.desktop.service.agents.providerAuthRecoveryJson
import app.andy.domain.excludingTemporary
import app.andy.model.AgentStatus
import app.andy.model.KnownHost
import app.andy.model.resolveKnownHost
import app.andy.model.AgentAutonomy
import app.andy.model.AgentContextualProvenance
import app.andy.model.AgentEvent
import app.andy.model.AgentKind
import app.andy.model.AgentLaneKind
import app.andy.model.AgentSandboxMode
import app.andy.model.acpSupported
import app.andy.model.defaultLane
import app.andy.model.permissionAutonomy
import app.andy.model.permissionSandbox
import app.andy.model.AgentModelCatalog
import app.andy.model.AgentReasoningEffort
import app.andy.model.AgentTask
import app.andy.model.AgentTaskDraft
import app.andy.model.AgentProviderQuota
import app.andy.model.AgentAttachment
import app.andy.model.AgentAttachmentKind
import app.andy.model.importedThreadTitle
import app.andy.model.withImportedVendorSession
import app.andy.model.LocalAgentRuntime
import app.andy.model.hasVendorCli
import app.andy.model.isModelBackend
import app.andy.model.localModelComboReady
import app.andy.model.localModelLaunchError
import app.andy.model.parseLocalAgentRuntime
import app.andy.model.prefixedLocalModelId
import app.andy.model.AgentUserInputRequest
import app.andy.model.ContextualActionKind
import app.andy.model.ProjectSpecDraft
import app.andy.service.AgentRunService
import app.andy.service.AutomationService
import app.andy.service.ChatAttachmentService
import app.andy.service.KanbanService
import app.andy.service.ProjectWorkflowService
import app.andy.service.RemoteHostBridgeService
import app.andy.service.UnavailableAutomationService
import app.andy.service.UnavailableChatAttachmentService
import app.andy.service.UnavailableKanbanService
import app.andy.service.UnavailableRemoteHostBridgeService
import app.andy.terminal.TmuxAndy
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File
import kotlin.time.Duration.Companion.seconds

private val ImagePathsSchema = buildJsonObject {
    put("type", "array")
    put("items", buildJsonObject { put("type", "string") })
    put(
        "description",
        "Raw local absolute image paths on the same host (jpg/jpeg/png/gif/webp)",
    )
}

private val AttachmentsSchema = buildJsonObject {
    put("type", "array")
    put(
        "description",
        "Managed text attachment descriptors previously staged via chat.attachment_* upload tools " +
            "(id, displayName, byteCount, sha256, optional lineCount/relativePath). Never include bodies.",
    )
    put(
        "items",
        buildJsonObject {
            put("type", "object")
            put(
                "properties",
                buildJsonObject {
                    put("id", buildJsonObject { put("type", "string") })
                    put("displayName", buildJsonObject { put("type", "string") })
                    put("kind", buildJsonObject { put("type", "string") })
                    put("mediaType", buildJsonObject { put("type", "string") })
                    put("byteCount", buildJsonObject { put("type", "number") })
                    put("lineCount", buildJsonObject { put("type", "number") })
                    put("sha256", buildJsonObject { put("type", "string") })
                    put("relativePath", buildJsonObject { put("type", "string") })
                },
            )
            put("required", buildJsonArray {
                add(JsonPrimitive("id"))
                add(JsonPrimitive("displayName"))
                add(JsonPrimitive("byteCount"))
                add(JsonPrimitive("sha256"))
            })
        },
    )
}

/** MCP argument keys that would smuggle a raw filesystem path in place of a managed evidence bundle id. */
private val DisallowedRawPathKeys = listOf("evidencePath", "evidencePaths", "filePath", "filePaths", "localPath")

private val agentToolsJson = Json { encodeDefaults = true; ignoreUnknownKeys = true }

/**
 * Registers agent/project/chat MCP tools that delegate to [AgentRunService] /
 * [ProjectWorkflowService].
 *
 * @param callerTaskId When this MCP session is bound to an Andy chat (HTTP URL
 *   `?andyTaskId=` or an explicit `callerTaskId` arg), omitted `autonomy` and
 *   `sandboxMode` on [chat.start] inherit from that parent so orchestrated
 *   workers match the parent's permission dial. Omitted `parentChatTaskId`
 *   defaults to the parent id. Omitted project and directory values inherit
 *   the same parent's project context as well.
 */
fun Server.registerAgentProjectTools(
    agentRuns: AgentRunService,
    projectWorkflows: ProjectWorkflowService,
    callerTaskId: String? = null,
    automations: AutomationService = UnavailableAutomationService,
    chatAttachments: ChatAttachmentService = UnavailableChatAttachmentService,
    kanban: KanbanService = UnavailableKanbanService,
    chatCompletionNotifier: app.andy.desktop.service.agents.ChatCompletionNotifier? = null,
    remoteHostBridge: RemoteHostBridgeService = UnavailableRemoteHostBridgeService,
) {
    fun register(
        name: String,
        description: String,
        properties: Map<String, JsonObject> = emptyMap(),
        required: List<String> = emptyList(),
        handler: suspend (Map<String, JsonElement>) -> CallToolResult,
    ) {
        val propertiesObject = buildJsonObject {
            properties.forEach { (k, v) -> put(k, v) }
        }
        addTool(
            name,
            description,
            ToolSchema(
                properties = propertiesObject,
                required = required.takeIf { it.isNotEmpty() },
            ),
        ) { request ->
            try {
                handler(request.arguments ?: emptyMap())
            } catch (e: Exception) {
                CallToolResult(
                    content = listOf(TextContent(text = "Error: ${e.message ?: e.toString()}")),
                    isError = true,
                )
            }
        }
    }

    fun str(args: Map<String, JsonElement>, key: String): String? =
        args[key]?.jsonPrimitive?.contentOrNull

    fun strList(args: Map<String, JsonElement>, key: String): List<String> =
        (args[key] as? JsonArray)
            ?.mapNotNull { it.jsonPrimitive.contentOrNull }
            .orEmpty()

    fun textResult(value: String) =
        CallToolResult(content = listOf(TextContent(text = value)))

    /**
     * Managed evidence bundle ids are the only way to attach investigation context over MCP
     * (§4/§5) — reject any argument that looks like it is trying to smuggle a raw filesystem
     * path instead, with a clear error pointing the caller at `contextBundleIds`.
     * Chat image attachments use the separate `imagePaths` parameter and are not covered here.
     */
    fun rejectRawEvidencePaths(args: Map<String, JsonElement>) {
        val found = DisallowedRawPathKeys.firstOrNull { it in args }
        if (found != null) {
            error(
                "'$found' is not accepted — Andy MCP tools only accept managed evidence bundle ids " +
                    "(contextBundleIds), never raw filesystem paths",
            )
        }
    }

    fun parseProvenance(args: Map<String, JsonElement>): AgentContextualProvenance? {
        val obj = args["provenance"] as? JsonObject ?: return null
        val sourceKindName = obj["sourceKind"]?.jsonPrimitive?.contentOrNull ?: return null
        val sourceKind = ContextualActionKind.entries.firstOrNull { it.name.equals(sourceKindName, ignoreCase = true) }
            ?: return null
        fun field(key: String) = obj[key]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        return AgentContextualProvenance(
            sourceKind = sourceKind,
            investigationId = field("investigationId"),
            eventId = field("eventId"),
            playbackMillis = obj["playbackMillis"]?.jsonPrimitive?.longOrNull,
            networkExchangeId = field("networkExchangeId"),
            crashId = field("crashId"),
            hierarchyNodeId = field("hierarchyNodeId"),
            packageName = field("packageName"),
            kanbanCardId = field("kanbanCardId"),
        )
    }

    register(
        name = "chat.list",
        description = "List Andy agent chats/tasks with status and metadata",
    ) {
        // Temporary chats are desktop-session-local; another agent must not be able to
        // enumerate or inspect one.
        val tasks = agentRuns.tasks.value.excludingTemporary()
        val tmuxAvailable = TmuxAndy.isAvailable()
        // One `list-sessions` answers liveness for every row — not N `has-session` forks.
        val liveTmuxSessions = if (tmuxAvailable) TmuxAndy.listSessions().toSet() else emptySet()
        val arr = buildJsonArray {
            tasks.forEach { task ->
                add(
                    buildJsonObject {
                        put("id", task.id)
                        put("title", task.title)
                        put("prompt", task.prompt)
                        put("agent", task.agent.name)
                        put("lane", task.lane.name)
                        put("status", task.status?.name.orEmpty())
                        put("projectId", task.projectId.orEmpty())
                        put("cwd", task.cwd.orEmpty())
                        put("originDir", task.originDir.orEmpty())
                        put("useWorktree", task.useWorktree)
                        put("worktreePath", task.worktreePath.orEmpty())
                        put("branchName", task.branchName.orEmpty())
                        put("ownsWorktree", task.ownsWorktree)
                        put("parentWorktreeTaskId", task.parentWorktreeTaskId.orEmpty())
                        put("parentChatTaskId", task.parentChatTaskId.orEmpty())
                        put("attachAndyMcp", task.attachAndyMcp)
                        put("autonomy", task.autonomy.name)
                        put("model", task.model.orEmpty())
                        put("sandboxMode", task.sandboxMode?.name.orEmpty())
                        put("unread", task.unread)
                        put("archived", task.archived)
                        put("transcriptCompressed", task.transcriptCompressed)
                        put("createdAtMillis", task.createdAtMillis)
                        put("startedAtMillis", task.startedAtMillis ?: 0L)
                        put("finishedAtMillis", task.finishedAtMillis ?: 0L)
                        put("resumable", task.resumable)
                        put("interrupted", task.interrupted)
                        put("stoppedByUser", task.stoppedByUser)
                        put("statusConfident", task.statusConfident)
                        put("exitCode", task.exitCode ?: Int.MIN_VALUE)
                        put("vendorSessionId", task.vendorSessionId.orEmpty())
                        put("acpSessionId", task.acpSessionId.orEmpty())
                        put("stopReason", task.stopReason.orEmpty())
                        put("errorMessage", task.errorMessage.orEmpty())
                        task.providerAuthRecoveryJson()?.let { put("providerAuthRecovery", it) }
                        put("automationId", task.automationId.orEmpty())
                        put("automationNotifyFailedOnly", task.automationNotifyFailedOnly)
                        put("automationSuppressOsNotify", task.automationSuppressOsNotify)
                        task.userInputRequest?.let { request ->
                            put("userInputRequest", userInputRequestJson(request))
                        }
                        put("planMode", task.planMode)
                        if (task.queuedFollowUps.isNotEmpty()) {
                            put(
                                "queuedFollowUps",
                                buildJsonArray {
                                    task.queuedFollowUps.forEach { queued ->
                                        add(
                                            buildJsonObject {
                                                put("text", queued.text)
                                                put("contextBundleIds", buildJsonArray {
                                                    queued.contextBundleIds.forEach { id -> add(JsonPrimitive(id)) }
                                                })
                                            },
                                        )
                                    }
                                },
                            )
                        }
                        put("tmuxSession", TmuxAndy.sessionName(task.id))
                        put(
                            "tmuxAlive",
                            tmuxAvailable && TmuxAndy.sessionName(task.id) in liveTmuxSessions,
                        )
                    },
                )
            }
        }
        textResult(arr.toString())
    }

    register(
        name = "chat.refresh_providers",
        description = "Re-detect installed provider CLIs and refresh model catalogs",
    ) {
        agentRuns.refreshCliStatuses()
        textResult(
            buildJsonObject {
                put("ok", true)
                put(
                    "available",
                    buildJsonArray {
                        agentRuns.cliStatuses.value.filter { it.available }.forEach { status ->
                            add(
                                buildJsonObject {
                                    put("id", status.kind.name)
                                    put("label", status.kind.label)
                                    put("version", status.version.orEmpty())
                                },
                            )
                        }
                    },
                )
            }.toString(),
        )
    }

    register(
        name = "chat.composer_options",
        description = "Catalog for starting a chat: providers, models, autonomy, projects",
    ) {
        // Use cached CLI/model probes — do not refresh here (that blocks the CLI for seconds).
        // Call chat.refresh_providers when discovery must re-run after a CLI install.
        val statuses = agentRuns.cliStatuses.value.associateBy { it.kind }
        val discovered = agentRuns.providerModels.value
        val localBackends = agentRuns.localModelBackends.value
        val agents = buildJsonArray {
            AgentKind.entries.forEach { kind ->
                val status = statuses[kind]
                val reachable = if (kind.isModelBackend) localBackends[kind] == true else status?.ready == true
                add(
                    buildJsonObject {
                        put("id", kind.name)
                        put("label", kind.label)
                        put("cliName", kind.cliName)
                        put("ready", if (kind.isModelBackend) {
                            LocalAgentRuntime.entries.any { runtime ->
                                localModelComboReady(reachable, statuses[runtime.agent])
                            }
                        } else {
                            status?.ready ?: false
                        })
                        put("acpReady", status?.acpReady ?: false)
                        put("acpSupported", kind.acpSupported)
                        put("available", status?.available ?: false)
                        put("version", status?.version.orEmpty())
                        put("issue", status?.issue?.title.orEmpty())
                        if (kind.isModelBackend) {
                            put("reachable", reachable)
                            put(
                                "runtimes",
                                buildJsonArray {
                                    LocalAgentRuntime.entries.forEach { runtime ->
                                        add(
                                            buildJsonObject {
                                                put("id", runtime.name)
                                                put("label", runtime.label)
                                                put("ready", localModelComboReady(reachable, statuses[runtime.agent]))
                                            },
                                        )
                                    }
                                },
                            )
                        }
                    },
                )
            }
        }
        val models = buildJsonObject {
            AgentKind.entries.forEach { kind ->
                val options = discovered[kind].orEmpty().ifEmpty { AgentModelCatalog.options(kind) }
                put(
                    kind.name,
                    buildJsonArray {
                        if (kind.hasVendorCli) {
                            add(
                                buildJsonObject {
                                    put("id", "")
                                    put("label", "provider default")
                                },
                            )
                        }
                        options.forEach { opt ->
                            add(
                                buildJsonObject {
                                    put("id", opt.id)
                                    put("label", opt.label)
                                },
                            )
                        }
                    },
                )
            }
        }
        val autonomies = buildJsonArray {
            AgentAutonomy.entries.forEach { autonomy ->
                add(
                    buildJsonObject {
                        put("id", autonomy.name)
                        put("label", autonomy.label)
                    },
                )
            }
        }
        val projects = buildJsonArray {
            add(
                buildJsonObject {
                    put("id", "")
                    put("label", "Inbox (no project)")
                    put("directory", "")
                },
            )
            for (id in projectWorkflows.projects.value.keys.sorted()) {
                val directory = projectWorkflows.projectContextDir(id).orEmpty()
                add(
                    buildJsonObject {
                        put("id", id)
                        put("label", id)
                        put("directory", directory)
                    },
                )
            }
        }
        textResult(
            buildJsonObject {
                put("agents", agents)
                put("models", models)
                put("autonomies", autonomies)
                put("projects", projects)
            }.toString(),
        )
    }

    register(
        name = "chat.events",
        description = "Read the structured transcript for an ACP chat",
        properties = mapOf(
            "taskId" to buildJsonObject { put("type", "string") },
        ),
        required = listOf("taskId"),
    ) { args ->
        val id = str(args, "taskId") ?: error("taskId required")
        val events = agentRuns.events(id).value
        textResult(buildJsonArray { events.forEach { add(it.toWire()) } }.toString())
    }

    register(
        name = "chat.search",
        description = "Search transcript body text across chats (user/assistant text and tool titles)",
        properties = mapOf(
            "query" to buildJsonObject { put("type", "string") },
        ),
        required = listOf("query"),
    ) { args ->
        val query = str(args, "query") ?: error("query required")
        val hits = agentRuns.searchTranscripts(query).toList()
        textResult(
            buildJsonArray {
                hits.forEach { hit ->
                    add(
                        buildJsonObject {
                            put("taskId", hit.taskId)
                            hit.projectId?.let { put("projectId", it) }
                            put("title", hit.title)
                            hit.projectName?.let { put("projectName", it) }
                            put("snippet", hit.snippet)
                            put("atMillis", hit.atMillis)
                        },
                    )
                }
            }.toString(),
        )
    }

    register(
        name = "chat.provider_preferences",
        description = "Read the default ACP or terminal lane for every agent provider",
    ) {
        textResult(
            buildJsonObject {
                put("providers", buildJsonArray {
                    AgentKind.entries.forEach { agent ->
                        add(buildJsonObject {
                            put("agent", agent.name)
                            put("lane", agentRuns.providerDefaults.value[agent]?.lane?.name ?: agent.defaultLane().name)
                            put("acpSupported", agent.acpSupported)
                        })
                    }
                })
            }.toString(),
        )
    }

    register(
        name = "chat.set_provider_lane",
        description = "Set the default transport lane for a provider",
        properties = mapOf(
            "agent" to buildJsonObject { put("type", "string") },
            "lane" to buildJsonObject { put("type", "string"); put("description", "ACP or Terminal") },
        ),
        required = listOf("agent", "lane"),
    ) { args ->
        val agent = AgentKind.entries.firstOrNull { it.name.equals(str(args, "agent"), ignoreCase = true) }
            ?: error("unknown agent")
        val lane = AgentLaneKind.entries.firstOrNull { it.name.equals(str(args, "lane"), ignoreCase = true) }
            ?: error("unknown lane; expected ACP or Terminal")
        agentRuns.setProviderLane(agent, lane)
        textResult("{\"ok\":true,\"agent\":\"${agent.name}\",\"lane\":\"${if (lane == AgentLaneKind.Acp && !agent.acpSupported) AgentLaneKind.Terminal else lane}\"}")
    }

    addTool(
        "chat.subscribe",
        "Stream structured transcript events for an ACP chat until cancelled",
        ToolSchema(
            properties = buildJsonObject {
                put("taskId", buildJsonObject { put("type", "string") })
            },
            required = listOf("taskId"),
        ),
    ) { request ->
        // Receiver is ClientConnection — required for mid-call notifications.
        try {
            val id = request.arguments?.get("taskId")?.jsonPrimitive?.contentOrNull
                ?: error("taskId required")
            runChatSubscribe(this, agentRuns, id)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            CallToolResult(
                content = listOf(TextContent(text = "Error: ${e.message ?: e.toString()}")),
                isError = true,
            )
        }
    }

    register(
        name = "chat.start",
        description = "Start a new agent chat/task",
        properties = mapOf(
            "prompt" to buildJsonObject {
                put("type", "string")
                put("description", "Initial prompt for the agent")
            },
            "agent" to buildJsonObject {
                put("type", "string")
                put("description", "ClaudeCode | Codex | Cursor | Antigravity | OpenCode | Pi | Hermes | OpenClaw | Goose | Ollama | LMStudio | OpenRouter")
            },
            "title" to buildJsonObject {
                put("type", "string")
                put("description", "Optional title")
            },
            "projectId" to buildJsonObject {
                put("type", "string")
                put("description", "Optional project id; inherited from the caller when omitted")
            },
            "directory" to buildJsonObject {
                put("type", "string")
                put("description", "Working directory; inherited from the caller when omitted")
            },
            "useWorktree" to buildJsonObject {
                put("type", "boolean")
                put("description", "Isolate the agent in a new git worktree")
            },
            "existingWorktreePath" to buildJsonObject {
                put("type", "string")
                put(
                    "description",
                    "Reuse an existing worktree instead of creating a new one " +
                        "(takes precedence over useWorktree when both are set)",
                )
            },
            "baseWorktreeTaskId" to buildJsonObject {
                put("type", "string")
                put("description", "Optional Andy task id whose worktree branch to fork from")
            },
            "baseRef" to buildJsonObject {
                put("type", "string")
                put(
                    "description",
                    "Optional branch the new worktree forks from (defaults to the project's current HEAD). " +
                        "Ignored when baseWorktreeTaskId is set.",
                )
            },
            "parentChatTaskId" to buildJsonObject {
                put("type", "string")
                put(
                    "description",
                    "Optional Andy task id of the chat this side chat is opened from. " +
                        "When omitted, defaults to callerTaskId / the MCP session's andyTaskId.",
                )
            },
            "attachAndyMcp" to buildJsonObject {
                put("type", "boolean")
                put(
                    "description",
                    "Attach Andy's own MCP server to the launched agent " +
                        "(required for orchestration skills that call chat.* tools)",
                )
            },
            "model" to buildJsonObject {
                put("type", "string")
                put("description", "Optional model id (empty = provider default). Required for Ollama, LM Studio, and OpenRouter.")
            },
            "reasoningEffort" to buildJsonObject {
                put("type", "string")
                put(
                    "description",
                    "Optional reasoning level when the model supports it " +
                        "(None | Minimal | Low | Medium | High | ExtraHigh | Max | Ultracode, " +
                        "or provider cli values like low/medium/high/xhigh). Omit for provider default.",
                )
            },
            "runtime" to buildJsonObject {
                put("type", "string")
                put("description", "Required for Ollama, LM Studio, and OpenRouter: OpenCode | Pi | Goose")
            },
            "lane" to buildJsonObject {
                put("type", "string")
                put("description", "Optional one-off lane override: ACP or Terminal")
            },
            "vendorSessionId" to buildJsonObject {
                put("type", "string")
                put(
                    "description",
                    "Optional provider thread/session id. Creates a local Andy chat that resumes " +
                        "that existing conversation instead of starting a new one.",
                )
            },
            "autonomy" to buildJsonObject {
                put("type", "string")
                put(
                    "description",
                    "ReadOnly | Standard | Full. When omitted, inherits the parent's permission " +
                        "dial: an explicit parent sandboxMode (e.g. None / sandbox disabled) wins " +
                        "over a stale autonomy value; otherwise the parent's autonomy. Falls back " +
                        "to Standard when no parent is known.",
                )
            },
            "sandboxMode" to buildJsonObject {
                put("type", "string")
                put(
                    "description",
                    "ReadOnly | WorkspaceWrite | None. When omitted, inherits the parent's " +
                        "sandbox (or the parent's autonomy default) so Full/allow-everything " +
                        "parents keep network approvals on ReadOnly advisors.",
                )
            },
            "callerTaskId" to buildJsonObject {
                put("type", "string")
                put(
                    "description",
                    "Optional Andy task id of the orchestrating parent. When autonomy / " +
                        "sandboxMode / parentChatTaskId are omitted, the child inherits from " +
                        "this parent. The andy CLI injects ANDY_TASK_ID here automatically.",
                )
            },
            "contextBundleIds" to buildJsonObject {
                put("type", "array")
                put("items", buildJsonObject { put("type", "string") })
                put("description", "Managed evidence bundle ids (§4) to attach; never raw filesystem paths")
            },
            "imagePaths" to ImagePathsSchema,
            "attachments" to AttachmentsSchema,
            "provenance" to buildJsonObject {
                put("type", "object")
                put(
                    "description",
                    "Where this contextual action originated: {sourceKind, investigationId?, eventId?, " +
                        "playbackMillis?, networkExchangeId?, crashId?, hierarchyNodeId?, packageName?, kanbanCardId?}",
                )
            },
            "notifyParentOnCompletion" to buildJsonObject {
                put("type", "boolean")
                put(
                    "description",
                    "When true, Andy queues a follow-up into parentChatTaskId when this task " +
                        "reaches Done/Error so the parent can stop between workers instead of polling",
                )
            },
        ),
        required = listOf("prompt", "agent"),
    ) { args ->
        rejectRawEvidencePaths(args)
        val vendorSessionId = str(args, "vendorSessionId")?.trim()?.takeIf { it.isNotBlank() }
        val prompt = str(args, "prompt").orEmpty()
        val attachments = parseAttachmentsArg(args)
        if (prompt.isBlank() && vendorSessionId == null && attachments.isEmpty()) error("prompt required")
        val agentName = str(args, "agent") ?: error("agent required")
        val agent = AgentKind.entries.firstOrNull {
            it.name.equals(agentName, ignoreCase = true) ||
                it.cliName.equals(agentName, ignoreCase = true)
        } ?: error("unknown agent: $agentName")
        val parentTask = inheritedParentTask(
            agentRuns = agentRuns,
            explicitCallerTaskId = str(args, "callerTaskId"),
            sessionCallerTaskId = callerTaskId,
        )
        val autonomyName = str(args, "autonomy")
        val autonomy = autonomyName?.let { name ->
            AgentAutonomy.entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
                ?: error("unknown autonomy: $name")
        } ?: parentTask?.permissionAutonomy() ?: AgentAutonomy.Standard
        val sandboxModeName = str(args, "sandboxMode")
        val sandboxMode = sandboxModeName?.let { name ->
            AgentSandboxMode.entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
                ?: error("unknown sandboxMode: $name")
        } ?: parentTask?.permissionSandbox()
        // When autonomy is explicitly ReadOnly and sandboxMode is omitted, keep the parent's
        // sandbox (including None). ACP advisors rely on that for network while edit tools
        // stay blocked by autonomy; CLI adapters that key only on sandbox (Codex) must map
        // ReadOnly autonomy to a read-only sandbox themselves.
        val runtime = parseLocalAgentRuntime(str(args, "runtime"))
            ?: parentTask?.takeIf { it.agent == agent }?.localRuntime
        val model = str(args, "model")?.takeIf { it.isNotBlank() }?.let { raw ->
            if (agent.isModelBackend) prefixedLocalModelId(agent, raw) else raw
        }
        val reasoningEffortName = str(args, "reasoningEffort")?.takeIf { it.isNotBlank() }
        val reasoningEffort = reasoningEffortName?.let { value ->
            AgentReasoningEffort.entries.firstOrNull {
                it.name.equals(value, ignoreCase = true) ||
                    it.cliValue.equals(value, ignoreCase = true) ||
                    it.label.equals(value, ignoreCase = true)
            } ?: error("unknown reasoningEffort: $value")
        }
        val existingWorktreePath = str(args, "existingWorktreePath")?.takeIf { it.isNotBlank() }
        val requestedUseWorktree = args["useWorktree"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull()
            ?: args["useWorktree"]?.jsonPrimitive?.booleanOrNull
            ?: false
        // Reuse wins over create when both are supplied (matches workflow draft normalization).
        val useWorktree = requestedUseWorktree && existingWorktreePath == null
        val projectId = str(args, "projectId")?.takeIf { it.isNotBlank() }
            ?: parentTask?.projectId
        val directory = str(args, "directory")?.takeIf { it.isNotBlank() }
            ?: parentTask?.let { parent ->
                // A child that creates a new worktree needs the repository root; a normal
                // child should continue in the parent's current worktree/directory.
                if (requestedUseWorktree) parent.originDir ?: parent.cwd else parent.cwd ?: parent.originDir
            }
        val attachAndyMcp = args["attachAndyMcp"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull()
            ?: args["attachAndyMcp"]?.jsonPrimitive?.booleanOrNull
            ?: false
        val notifyParentOnCompletion =
            args["notifyParentOnCompletion"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull()
                ?: args["notifyParentOnCompletion"]?.jsonPrimitive?.booleanOrNull
                ?: false
        val imagePaths = parseImagePathsArg(args)
        val draft = AgentTaskDraft(
                title = str(args, "title")?.takeIf { it.isNotBlank() }
                    ?: prompt.take(48).ifBlank { agent.importedThreadTitle() },
                prompt = prompt,
                agent = agent,
                localRuntime = runtime,
                projectId = projectId,
                directory = directory,
                useWorktree = useWorktree,
                existingWorktreePath = existingWorktreePath,
                baseWorktreeTaskId = str(args, "baseWorktreeTaskId")?.takeIf { it.isNotBlank() },
                baseRef = str(args, "baseRef")?.takeIf { it.isNotBlank() },
                parentChatTaskId = str(args, "parentChatTaskId")?.takeIf { it.isNotBlank() }
                    ?: parentTask?.id,
                notifyParentOnCompletion = notifyParentOnCompletion,
                attachAndyMcp = attachAndyMcp,
                autonomy = autonomy,
                sandboxMode = sandboxMode,
                model = model,
                reasoningEffort = reasoningEffort,
                lane = str(args, "lane")?.let { name ->
                    AgentLaneKind.entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
                        ?: error("unknown lane; expected ACP or Terminal")
                },
                imagePaths = imagePaths,
                attachments = attachments,
                contextBundleIds = strList(args, "contextBundleIds"),
                provenance = parseProvenance(args),
                vendorSessionId = vendorSessionId,
            ).let { if (vendorSessionId != null) it.withImportedVendorSession(vendorSessionId) else it }
        draft.localModelLaunchError()?.let { error(it) }
        val task = agentRuns.createAndStart(draft)
        if (task.status == AgentStatus.Error) {
            CallToolResult(
                content = listOf(
                    TextContent(
                        text = task.errorMessage?.takeIf { it.isNotBlank() } ?: "task failed to start",
                    ),
                ),
                isError = true,
            )
        } else {
            textResult(
                buildJsonObject {
                    put("id", task.id)
                    put("status", task.status?.name.orEmpty())
                    put("tmuxSession", TmuxAndy.sessionName(task.id))
                    put("attach", "tmux -L andy attach -t ${TmuxAndy.sessionName(task.id)}")
                }.toString(),
            )
        }
    }

    register(
        name = "chat.stop",
        description = "Stop a running agent chat",
        properties = mapOf(
            "taskId" to buildJsonObject {
                put("type", "string")
                put("description", "Task id")
            },
        ),
        required = listOf("taskId"),
    ) { args ->
        val id = str(args, "taskId") ?: error("taskId required")
        agentRuns.stop(id)
        textResult("""{"ok":true,"id":"$id"}""")
    }

    register(
        name = "chat.mark_read",
        description = "Clear the unread badge for a chat (e.g. when opened)",
        properties = mapOf(
            "taskId" to buildJsonObject { put("type", "string") },
        ),
        required = listOf("taskId"),
    ) { args ->
        val id = str(args, "taskId") ?: error("taskId required")
        agentRuns.markRead(id)
        textResult("""{"ok":true,"id":"$id"}""")
    }

    register(
        name = "chat.set_viewing",
        description = "Track which chat the user is viewing so unread badges and status attention are suppressed",
        properties = mapOf(
            "taskId" to buildJsonObject {
                put("type", "string")
                put("description", "Omit to clear all viewing state")
            },
            "viewing" to buildJsonObject { put("type", "boolean") },
        ),
        required = listOf("viewing"),
    ) { args ->
        val viewing = args["viewing"]?.jsonPrimitive?.booleanOrNull ?: error("viewing required")
        val id = str(args, "taskId")
        agentRuns.setChatViewing(id, viewing)
        textResult("""{"ok":true,"viewing":$viewing,"id":"${id.orEmpty()}"}""")
    }

    register(
        name = "chat.set_app_focus",
        description = "Track whether the Andy window is foreground; a chat open behind another " +
            "app still earns unread badges and notifications",
        properties = mapOf(
            "focused" to buildJsonObject { put("type", "boolean") },
        ),
        required = listOf("focused"),
    ) { args ->
        val focused = args["focused"]?.jsonPrimitive?.booleanOrNull ?: error("focused required")
        agentRuns.setAppForeground(focused)
        textResult("""{"ok":true,"focused":$focused}""")
    }

    register(
        name = "chat.mark_unread",
        description = "Mark a chat unread so list/dock badges show again",
        properties = mapOf(
            "taskId" to buildJsonObject { put("type", "string") },
        ),
        required = listOf("taskId"),
    ) { args ->
        val id = str(args, "taskId") ?: error("taskId required")
        agentRuns.markUnread(id)
        textResult("""{"ok":true,"id":"$id"}""")
    }

    register(
        name = "chat.archive",
        description = "Hide a finished chat from the default list without deleting it",
        properties = mapOf(
            "taskId" to buildJsonObject { put("type", "string") },
        ),
        required = listOf("taskId"),
    ) { args ->
        val id = str(args, "taskId") ?: error("taskId required")
        agentRuns.archive(id)
        textResult("""{"ok":true,"id":"$id"}""")
    }

    register(
        name = "chat.unarchive",
        description = "Restore an archived chat to the default list",
        properties = mapOf(
            "taskId" to buildJsonObject { put("type", "string") },
        ),
        required = listOf("taskId"),
    ) { args ->
        val id = str(args, "taskId") ?: error("taskId required")
        agentRuns.unarchive(id)
        textResult("""{"ok":true,"id":"$id"}""")
    }

    register(
        name = "chat.reconcile",
        description = "Repair a chat left in a contradictory Working/finished state after a crash or stale scrape",
        properties = mapOf(
            "taskId" to buildJsonObject { put("type", "string") },
        ),
        required = listOf("taskId"),
    ) { args ->
        val id = str(args, "taskId") ?: error("taskId required")
        (agentRuns as? DesktopAgentRunService)?.reconcileStaleActiveTaskIfNeeded(id, force = true)
        val task = agentRuns.tasks.value.excludingTemporary().firstOrNull { it.id == id }
        textResult(
            buildJsonObject {
                put("ok", true)
                put("id", id)
                put("status", task?.status?.name.orEmpty())
                put("unread", task?.unread ?: false)
                put("finishedAtMillis", task?.finishedAtMillis ?: 0L)
            }.toString(),
        )
    }

    register(
        name = "chat.delete",
        description = "Delete an agent chat/task and its artifacts",
        properties = mapOf(
            "taskId" to buildJsonObject { put("type", "string") },
            "removeWorktree" to buildJsonObject {
                put("type", "boolean")
                put("description", "Also remove an owned git worktree")
            },
            "force" to buildJsonObject {
                put("type", "boolean")
                put("description", "Delete even when child worktrees still reference this task")
            },
        ),
        required = listOf("taskId"),
    ) { args ->
        val id = str(args, "taskId") ?: error("taskId required")
        val removeWorktree = args["removeWorktree"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull()
            ?: args["removeWorktree"]?.jsonPrimitive?.booleanOrNull
            ?: false
        val force = args["force"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull()
            ?: args["force"]?.jsonPrimitive?.booleanOrNull
            ?: false
        when (val outcome = agentRuns.delete(id, removeWorktree, force)) {
            is app.andy.model.WorktreeDeleteOutcome.BlockedByChildren -> {
                textResult(
                    buildJsonObject {
                        put("ok", false)
                        put("blockedByChildren", true)
                        put("id", id)
                        put(
                            "children",
                            buildJsonArray {
                                outcome.children.forEach { child ->
                                    add(
                                        buildJsonObject {
                                            put("taskId", child.taskId)
                                            put("title", child.title)
                                            put("branch", child.branch)
                                            put("path", child.path)
                                        },
                                    )
                                }
                            },
                        )
                    }.toString(),
                )
            }
            app.andy.model.WorktreeDeleteOutcome.Deleted -> textResult("""{"ok":true,"id":"$id"}""")
        }
    }

    register(
        name = "chat.resume",
        description = "Send a follow-up message to an agent chat (reattaches if needed)",
        properties = mapOf(
            "taskId" to buildJsonObject { put("type", "string") },
            "followUp" to buildJsonObject { put("type", "string") },
            "contextBundleIds" to buildJsonObject {
                put("type", "array")
                put("items", buildJsonObject { put("type", "string") })
                put("description", "Managed evidence bundle ids (§4) to attach; never raw filesystem paths")
            },
            "imagePaths" to ImagePathsSchema,
            "attachments" to AttachmentsSchema,
        ),
        required = listOf("taskId", "followUp"),
    ) { args ->
        rejectRawEvidencePaths(args)
        val id = str(args, "taskId") ?: error("taskId required")
        val followUp = str(args, "followUp") ?: error("followUp required")
        val imagePaths = parseImagePathsArg(args)
        val attachments = parseAttachmentsArg(args)
        agentRuns.resume(
            id,
            followUp,
            imagePaths = imagePaths,
            contextBundleIds = strList(args, "contextBundleIds"),
            attachments = attachments,
        )
        textResult("""{"ok":true,"id":"$id"}""")
    }

    register(
        name = "chat.queue_follow_up",
        description = "Queue a follow-up message for an agent chat instead of sending immediately",
        properties = mapOf(
            "taskId" to buildJsonObject { put("type", "string") },
            "followUp" to buildJsonObject { put("type", "string") },
            "contextBundleIds" to buildJsonObject {
                put("type", "array")
                put("items", buildJsonObject { put("type", "string") })
                put("description", "Managed evidence bundle ids (§4) to attach; never raw filesystem paths")
            },
            "imagePaths" to ImagePathsSchema,
            "attachments" to AttachmentsSchema,
        ),
        required = listOf("taskId", "followUp"),
    ) { args ->
        rejectRawEvidencePaths(args)
        val id = str(args, "taskId") ?: error("taskId required")
        val followUp = str(args, "followUp") ?: error("followUp required")
        val imagePaths = parseImagePathsArg(args)
        val attachments = parseAttachmentsArg(args)
        val queuedBefore = agentRuns.tasks.value.excludingTemporary()
            .firstOrNull { it.id == id }
            ?.queuedFollowUps
            ?.size
            ?: 0
        agentRuns.queueFollowUp(
            id,
            followUp,
            imagePaths = imagePaths,
            contextBundleIds = strList(args, "contextBundleIds"),
            attachments = attachments,
        )
        val queuedAfter = agentRuns.tasks.value.excludingTemporary()
            .firstOrNull { it.id == id }
            ?.queuedFollowUps
            ?.size
            ?: 0
        // Immediate delivery injects into the live session without growing the queue.
        textResult(
            buildJsonObject {
                put("ok", true)
                put("id", id)
                put("queued", queuedAfter > queuedBefore)
            }.toString(),
        )
    }

    register(
        name = "chat.remove_queued_follow_up",
        description = "Remove a queued follow-up at the given index",
        properties = mapOf(
            "taskId" to buildJsonObject { put("type", "string") },
            "queueIndex" to buildJsonObject { put("type", "integer") },
        ),
        required = listOf("taskId", "queueIndex"),
    ) { args ->
        val id = str(args, "taskId") ?: error("taskId required")
        val queueIndex = args["queueIndex"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
            ?: error("queueIndex required")
        agentRuns.removeQueuedFollowUp(id, queueIndex)
        textResult("""{"ok":true,"id":"$id","queueIndex":$queueIndex}""")
    }

    register(
        name = "chat.send_queued_follow_up",
        description = "Send a queued follow-up at the given index when the chat is idle",
        properties = mapOf(
            "taskId" to buildJsonObject { put("type", "string") },
            "queueIndex" to buildJsonObject { put("type", "integer") },
        ),
        required = listOf("taskId", "queueIndex"),
    ) { args ->
        val id = str(args, "taskId") ?: error("taskId required")
        val queueIndex = args["queueIndex"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
            ?: error("queueIndex required")
        agentRuns.sendQueuedFollowUp(id, queueIndex)
        textResult("""{"ok":true,"id":"$id","queueIndex":$queueIndex}""")
    }

    register(
        name = "chat.send_next_queued_follow_up",
        description = "Send the next queued follow-up when the chat is idle",
        properties = mapOf(
            "taskId" to buildJsonObject { put("type", "string") },
        ),
        required = listOf("taskId"),
    ) { args ->
        val id = str(args, "taskId") ?: error("taskId required")
        agentRuns.sendNextQueuedFollowUp(id)
        textResult("""{"ok":true,"id":"$id"}""")
    }

    register(
        name = "chat.update_plan_mode",
        description = "Toggle Andy plan mode for follow-ups and sync the live ACP session when supported",
        properties = mapOf(
            "taskId" to buildJsonObject { put("type", "string") },
            "planMode" to buildJsonObject { put("type", "boolean") },
        ),
        required = listOf("taskId", "planMode"),
    ) { args ->
        val id = str(args, "taskId") ?: error("taskId required")
        val planMode = args["planMode"]?.jsonPrimitive?.booleanOrNull ?: error("planMode required")
        agentRuns.updatePlanMode(id, planMode)
        textResult("""{"ok":true,"id":"$id","planMode":$planMode}""")
    }

    register(
        name = "chat.set_mode",
        description = "Switch the live ACP session mode for providers that advertise modes",
        properties = mapOf(
            "taskId" to buildJsonObject { put("type", "string") },
            "modeId" to buildJsonObject { put("type", "string") },
        ),
        required = listOf("taskId", "modeId"),
    ) { args ->
        val id = str(args, "taskId") ?: error("taskId required")
        val modeId = str(args, "modeId") ?: error("modeId required")
        agentRuns.setAcpSessionMode(id, modeId)
        textResult("""{"ok":true,"id":"$id","modeId":"$modeId"}""")
    }

    register(
        name = "chat.respond",
        description = "Respond to a waiting user-input request on an agent chat",
        properties = mapOf(
            "taskId" to buildJsonObject { put("type", "string") },
            "requestId" to buildJsonObject { put("type", "string") },
            "answers" to buildJsonObject {
                put("type", "object")
                put("description", "Map of questionId -> answer")
            },
        ),
        required = listOf("taskId", "requestId", "answers"),
    ) { args ->
        val id = str(args, "taskId") ?: error("taskId required")
        val requestId = str(args, "requestId") ?: error("requestId required")
        val answersObj = args["answers"] as? JsonObject ?: error("answers must be object")
        val answers = answersObj.mapValues { it.value.jsonPrimitive.content }
        agentRuns.respondToUserInput(id, requestId, answers)
        textResult("""{"ok":true,"id":"$id"}""")
    }

    register(
        name = "chat.status",
        description = "Get live session status for a chat",
        properties = mapOf(
            "taskId" to buildJsonObject { put("type", "string") },
            "includeTmuxAlive" to buildJsonObject {
                put("type", "boolean")
                put(
                    "description",
                    "When false, skip the tmux liveness probe (safe for high-frequency ACP polls). Default true.",
                )
            },
        ),
        required = listOf("taskId"),
    ) { args ->
        val id = str(args, "taskId") ?: error("taskId required")
        val includeTmuxAlive = args["includeTmuxAlive"]?.jsonPrimitive?.booleanOrNull ?: true
        val task = agentRuns.tasks.value.excludingTemporary().firstOrNull { it.id == id }
        textResult(
            buildJsonObject {
                put("id", id)
                put("title", task?.title.orEmpty())
                put("status", task?.status?.name.orEmpty())
                put("lane", task?.lane?.name.orEmpty())
                put("autonomy", task?.autonomy?.name.orEmpty())
                put("planMode", task?.planMode == true)
                put("workflowStage", task?.workflowStage?.name.orEmpty())
                put("statusConfident", task?.statusConfident ?: false)
                put(
                    "tmuxAlive",
                    // Prefer the cached list-sessions snapshot; optional skip for ACP pollers.
                    includeTmuxAlive && TmuxAndy.isAvailable() && TmuxAndy.sessionExists(id),
                )
                put("tmuxSession", TmuxAndy.sessionName(id))
                put("cwd", task?.cwd.orEmpty())
                put("originDir", task?.originDir.orEmpty())
                put("errorMessage", task?.errorMessage.orEmpty())
                task?.providerAuthRecoveryJson()?.let { put("providerAuthRecovery", it) }
                put(
                    "messageDeliveryMode",
                    (agentRuns as? DesktopAgentRunService)
                        ?.agentMessageDeliveryMode()
                        ?.name
                        ?: "Immediate",
                )
                // CLI attach viewer polls this for the queue panel; keep shape aligned with chat.list.
                task?.queuedFollowUps?.takeIf { it.isNotEmpty() }?.let { queuedFollowUps ->
                    put(
                        "queuedFollowUps",
                        buildJsonArray {
                            queuedFollowUps.forEach { queued ->
                                add(
                                    buildJsonObject {
                                        put("text", queued.text)
                                        put("contextBundleIds", buildJsonArray {
                                            queued.contextBundleIds.forEach { bid -> add(JsonPrimitive(bid)) }
                                        })
                                    },
                                )
                            }
                        },
                    )
                }
                // ACP CLI hydrate: status alone only showed "Blocked"; include the pending
                // permission/question so attach can render y/n/a without waiting on subscribe.
                task?.userInputRequest?.let { request ->
                    put("userInputRequest", userInputRequestJson(request))
                }
            }.toString(),
        )
    }

    register(
        name = "chat.await",
        description = "Long-poll until one of the given chats reaches a matching status " +
            "(terminal/blocked/any). Bounded timeout; re-arm on timedOut.",
        properties = mapOf(
            "taskIds" to buildJsonObject {
                put("type", "array")
                put("items", buildJsonObject { put("type", "string") })
                put("description", "Worker chat task ids to watch")
            },
            "until" to buildJsonObject {
                put("type", "string")
                put("description", "terminal | blocked | any (default any)")
            },
            "timeoutSeconds" to buildJsonObject {
                put("type", "integer")
                put("description", "Default 120, max 300")
            },
        ),
        required = listOf("taskIds"),
    ) { args ->
        val notifier = chatCompletionNotifier
            ?: error("chat.await is unavailable in this Andy session")
        val ids = strList(args, "taskIds")
        if (ids.isEmpty()) error("taskIds required")
        val until = app.andy.desktop.service.agents.ChatCompletionNotifier.parseUntil(str(args, "until"))
        val timeoutSeconds = args["timeoutSeconds"]?.jsonPrimitive?.longOrNull?.toInt()
            ?: args["timeoutSeconds"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
            ?: 120
        val result = notifier.awaitAny(
            taskIds = ids,
            until = until,
            timeout = timeoutSeconds.coerceIn(1, 300).seconds,
        )
        textResult(
            buildJsonObject {
                put("timedOut", result.timedOut)
                put("taskId", result.taskId?.let { JsonPrimitive(it) } ?: kotlinx.serialization.json.JsonNull)
                put("status", result.status?.name?.let { JsonPrimitive(it) } ?: kotlinx.serialization.json.JsonNull)
            }.toString(),
        )
    }

    register(
        name = "agent_status",
        description = "Optional: report agent turn status to Andy (writes .andy/<taskId>/status.json). For most agents Andy infers working/idle from the terminal; Antigravity also uses this file from hooks/title agent_state.",
        properties = mapOf(
            "taskId" to buildJsonObject {
                put("type", "string")
                put("description", "Andy chat/task id")
            },
            "status" to buildJsonObject {
                put("type", "string")
                put("description", "working | blocked | done | error")
            },
        ),
        required = listOf("taskId", "status"),
    ) { args ->
        val id = str(args, "taskId") ?: error("taskId required")
        val statusRaw = str(args, "status")?.trim()?.lowercase() ?: error("status required")
        val status = when (statusRaw) {
            "working" -> AgentStatus.Working
            "blocked" -> AgentStatus.Blocked
            "done" -> AgentStatus.Done
            "error", "failed" -> AgentStatus.Error
            else -> error("status must be working, blocked, done, or error")
        }
        val task = agentRuns.tasks.value.firstOrNull { it.id == id } ?: error("unknown task: $id")
        val artifactDir = AgentWorkflowArtifacts.dirFor(task.cwd?.let(::File), id)
        appendAgentStatus(artifactDir, status)
        textResult(
            buildJsonObject {
                put("ok", true)
                put("taskId", id)
                put("status", status.name.lowercase())
                put("artifactDir", artifactDir.absolutePath)
            }.toString(),
        )
    }

    register(
        name = "settings.openrouter_key_status",
        description = "Whether an OpenRouter API key is saved on the agent host (OS keychain). Never returns the secret.",
    ) {
        textResult(
            buildJsonObject {
                put("present", agentRuns.openRouterApiKeyPresent())
            }.toString(),
        )
    }

    register(
        name = "settings.openrouter_key_set",
        description = "Save the OpenRouter API key to the agent-host OS keychain (not workspace.properties).",
        properties = mapOf(
            "apiKey" to buildJsonObject {
                put("type", "string")
                put("description", "OpenRouter API key (sk-or-...)")
            },
        ),
        required = listOf("apiKey"),
    ) { args ->
        val key = str(args, "apiKey")?.trim().orEmpty()
        val result = agentRuns.setOpenRouterApiKey(key)
        if (!result.isSuccess) error(result.stderr.ifBlank { result.stdout.ifBlank { "failed to save key" } })
        textResult(
            buildJsonObject {
                put("ok", true)
                put("message", result.stdout)
            }.toString(),
        )
    }

    register(
        name = "settings.openrouter_key_clear",
        description = "Remove the OpenRouter API key from the agent-host OS keychain.",
    ) {
        val result = agentRuns.clearOpenRouterApiKey()
        if (!result.isSuccess) error(result.stderr.ifBlank { result.stdout.ifBlank { "failed to clear key" } })
        textResult(
            buildJsonObject {
                put("ok", true)
                put("message", result.stdout)
            }.toString(),
        )
    }

    register(
        name = "settings.provider_quotas",
        description = "Refresh and return provider account quota windows known to the agent host.",
    ) {
        agentRuns.refreshProviderQuotas()
        textResult(
            buildJsonObject {
                put(
                    "quotas",
                    buildJsonObject {
                        agentRuns.providerQuotas.value.forEach { (kind, quota) ->
                            put(kind.name, quota.toJsonObject())
                        }
                    },
                )
            }.toString(),
        )
    }

    register(
        name = "chat.provider_login",
        description = "Open a host terminal to sign into a provider CLI (Claude /login, etc.). " +
            "OAuth still requires the user on the Andy host. Returns the login command for copy/paste clients.",
        properties = mapOf(
            "agent" to buildJsonObject {
                put("type", "string")
                put("description", "AgentKind name or cli name (e.g. ClaudeCode, claude)")
            },
            "taskId" to buildJsonObject {
                put("type", "string")
                put("description", "Optional chat id — uses that chat's agent when agent is omitted")
            },
        ),
    ) { args ->
        val taskId = str(args, "taskId")
        val agentName = str(args, "agent")?.trim().orEmpty()
        val agent = when {
            agentName.isNotEmpty() ->
                AgentKind.entries.firstOrNull {
                    it.name.equals(agentName, ignoreCase = true) ||
                        it.cliName.equals(agentName, ignoreCase = true)
                } ?: error("unknown agent: $agentName")
            !taskId.isNullOrBlank() ->
                agentRuns.tasks.value.firstOrNull { it.id == taskId }?.agent
                    ?: error("task not found: $taskId")
            else -> error("agent or taskId required")
        }
        val command = agentRuns.providerLoginCommand(agent)
        val result = agentRuns.openProviderLogin(agent)
        val opened = result.isSuccess
        textResult(
            buildJsonObject {
                put("ok", true)
                put("agent", agent.name)
                put("command", command)
                put("opened", opened)
                put("instructions", app.andy.model.providerLoginInstructions(agent))
                put("remoteInstructions", app.andy.model.providerLoginRemoteInstructions(agent))
                put(
                    "message",
                    when {
                        opened ->
                            result.stdout.ifBlank { app.andy.model.providerLoginOpenedMessage(agent) }
                        else ->
                            result.stderr.ifBlank { "Could not open Terminal on the Andy host" }
                    },
                )
            }.toString(),
        )
    }

    register(
        name = "chat.attach_command",
        description = "Return the tmux attach command for a chat's live terminal",
        properties = mapOf(
            "taskId" to buildJsonObject { put("type", "string") },
        ),
        required = listOf("taskId"),
    ) { args ->
        val id = str(args, "taskId") ?: error("taskId required")
        textResult(
            buildJsonObject {
                put("command", "tmux -L andy attach -t ${TmuxAndy.sessionName(id)}")
                val binary = if (TmuxAndy.isAvailable()) TmuxAndy.tmuxBinary() else "tmux"
                put("argv", buildJsonArray {
                    add(JsonPrimitive(binary))
                    add(JsonPrimitive("-L"))
                    add(JsonPrimitive("andy"))
                    add(JsonPrimitive("attach-session"))
                    add(JsonPrimitive("-t"))
                    add(JsonPrimitive(TmuxAndy.sessionName(id)))
                })
            }.toString(),
        )
    }

    register(
        name = "chat.reattach",
        description = "Quietly reopen an ended chat's provider CLI session (no follow-up). " +
            "No-op if the tmux session is already alive. Use chat.resume when reattach is impossible.",
        properties = mapOf(
            "taskId" to buildJsonObject { put("type", "string") },
        ),
        required = listOf("taskId"),
    ) { args ->
        val id = str(args, "taskId") ?: error("taskId required")
        val tmuxAlive = TmuxAndy.isAvailable() && TmuxAndy.hasSession(id)
        // Alive + not broken is enough. Requiring isActive/isTerminalLive used a 1s
        // session-list cache that could miss a Done-but-still-open pane and kill it.
        val healthySession = tmuxAlive && !TmuxAndy.sessionLooksBroken(id)
        if (healthySession) {
            textResult(
                buildJsonObject {
                    put("ok", true)
                    put("id", id)
                    put("tmuxAlive", true)
                    put("reattached", false)
                }.toString(),
            )
        } else if (tmuxAlive) {
            TmuxAndy.killSession(id)
            agentRuns.reattachSession(id)
            val appeared = TmuxAndy.waitForSession(id, timeoutMs = 30_000)
            textResult(
                buildJsonObject {
                    put("ok", appeared)
                    put("id", id)
                    put("tmuxAlive", appeared)
                    put("reattached", true)
                    if (!appeared) {
                        put("error", "reattach started but tmux session did not appear")
                    }
                }.toString(),
            )
        } else if (agentRuns.canReattachSession(id)) {
            agentRuns.reattachSession(id)
            val appeared = TmuxAndy.waitForSession(id, timeoutMs = 30_000)
            textResult(
                buildJsonObject {
                    put("ok", appeared)
                    put("id", id)
                    put("tmuxAlive", appeared)
                    put("reattached", true)
                    if (!appeared) {
                        put("error", "reattach started but tmux session did not appear")
                    }
                }.toString(),
            )
        } else {
            textResult(
                buildJsonObject {
                    put("ok", false)
                    put("id", id)
                    put("tmuxAlive", false)
                    put("reattached", false)
                    put(
                        "error",
                        "cannot reattach (missing vendor session); use chat.resume",
                    )
                }.toString(),
            )
        }
    }

    suspend fun requireKnownHost(rawRef: String): KnownHost {
        val ref = rawRef.trim()
        if (ref.isEmpty()) error("host is required")
        val cached = agentRuns.loadKnownHosts(forceRefresh = false)
        return resolveKnownHost(ref, cached)
            ?: resolveKnownHost(ref, agentRuns.loadKnownHosts(forceRefresh = true))
            ?: error("Unknown host '$rawRef'. Call host.list to see known hosts.")
    }

    register(
        name = "host.list",
        description = "List remote hosts known to and accessible from this machine (saved SSH targets, ~/.ssh/config, online Tailscale peers)",
        properties = mapOf(
            "refresh" to buildJsonObject { put("type", "boolean") },
        ),
    ) { args ->
        val refresh = args["refresh"]?.jsonPrimitive?.booleanOrNull == true
        val hosts = agentRuns.loadKnownHosts(forceRefresh = refresh)
        val arr = buildJsonArray {
            hosts.forEach { host -> add(host.toMcpJson()) }
        }
        textResult(arr.toString())
    }

    register(
        name = "host.projects",
        description = "List Andy projects stored on a remote host (from ~/.andy/actions.toml and remote andyd) using Andy's internal SSH bridge and saved credentials",
        properties = mapOf(
            "host" to buildJsonObject {
                put("type", "string")
                put("description", "Host #token, alias, IP/address, or sshTarget from host.list")
            },
        ),
        required = listOf("host"),
    ) { args ->
        val hostRef = str(args, "host") ?: error("host required")
        val host = requireKnownHost(hostRef)
        val result = remoteHostBridge.listProjects(host).getOrThrow()
        textResult(
            buildJsonObject {
                put("host", host.toMcpJson())
                put("andydRunning", result.andydRunning)
                result.warning?.let { put("warning", it) }
                put(
                    "projects",
                    buildJsonArray {
                        result.projects.forEach { proj ->
                            add(
                                buildJsonObject {
                                    put("id", proj.id)
                                    put("name", proj.name)
                                    put("directory", proj.directory)
                                    proj.taskCount?.let { put("taskCount", it) }
                                },
                            )
                        }
                    },
                )
            }.toString(),
        )
    }

    register(
        name = "host.mcp_call",
        description = "Call any MCP tool on a remote host's andyd daemon over an Andy-managed SSH tunnel (e.g. chat.start, chat.list, chat.status, chat.await, project.list, chat.composer_options, list_devices)",
        properties = mapOf(
            "host" to buildJsonObject {
                put("type", "string")
                put("description", "Host #token, alias, IP/address, or sshTarget from host.list")
            },
            "tool" to buildJsonObject {
                put("type", "string")
                put("description", "MCP tool name on the remote host's andyd")
            },
            "arguments" to buildJsonObject {
                put("type", "object")
                put("description", "Optional JSON object of arguments for the remote MCP tool")
            },
        ),
        required = listOf("host", "tool"),
    ) { args ->
        val hostRef = str(args, "host") ?: error("host required")
        val tool = str(args, "tool")?.trim()?.takeIf { it.isNotEmpty() } ?: error("tool required")
        val host = requireKnownHost(hostRef)
        val rawArgs = args["arguments"]?.let { el ->
            when (el) {
                is JsonObject -> el.toString()
                else -> error("arguments must be a JSON object")
            }
        } ?: "{}"
        val text = remoteHostBridge.mcpCall(host, tool, rawArgs).getOrThrow()
        textResult(text)
    }

    register(
        name = "host.exec",
        description = "Execute a shell command on a remote host using Andy's internal SSH bridge and saved credentials (never exposes passwords)",
        properties = mapOf(
            "host" to buildJsonObject {
                put("type", "string")
                put("description", "Host #token, alias, IP/address, or sshTarget from host.list")
            },
            "command" to buildJsonObject {
                put("type", "string")
                put("description", "Shell command to execute on the remote host")
            },
            "cwd" to buildJsonObject {
                put("type", "string")
                put("description", "Optional working directory on the remote host")
            },
            "timeoutSeconds" to buildJsonObject {
                put("type", "integer")
                put("description", "Optional timeout in seconds (default 60, max 300)")
            },
        ),
        required = listOf("host", "command"),
    ) { args ->
        val hostRef = str(args, "host") ?: error("host required")
        val command = str(args, "command")?.trim()?.takeIf { it.isNotEmpty() } ?: error("command required")
        val cwd = str(args, "cwd")?.trim()?.takeIf { it.isNotEmpty() }
        val timeoutSeconds = args["timeoutSeconds"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 60
        val host = requireKnownHost(hostRef)
        val execResult = remoteHostBridge.exec(host, command, cwd, timeoutSeconds).getOrThrow()
        textResult(
            buildJsonObject {
                put("host", host.token)
                put("sshTarget", host.sshTarget)
                put("exitCode", execResult.exitCode)
                put("stdout", execResult.stdout)
                put("stderr", execResult.stderr)
            }.toString(),
        )
    }

    register(
        name = "project.list",
        description = "List project workflow states",
    ) {
        val projects = projectWorkflows.projects.value
        val arr = buildJsonArray {
            projects.forEach { (id, state) ->
                add(
                    buildJsonObject {
                        put("projectId", id)
                        put("taskCount", state.tasks.size)
                        put("scratchpadLen", state.scratchpad.length)
                    },
                )
            }
        }
        textResult(arr.toString())
    }

    register(
        name = "workflow.save_spec",
        description = "Create or update a project spec draft",
        properties = mapOf(
            "projectId" to buildJsonObject { put("type", "string") },
            "title" to buildJsonObject { put("type", "string") },
            "brief" to buildJsonObject { put("type", "string") },
            "taskId" to buildJsonObject { put("type", "string") },
            "agent" to buildJsonObject { put("type", "string") },
            "model" to buildJsonObject { put("type", "string") },
            "includeScratchpad" to buildJsonObject { put("type", "boolean") },
            "grillMeEnabled" to buildJsonObject { put("type", "boolean") },
        ),
        required = listOf("projectId", "title", "brief"),
    ) { args ->
        val projectId = str(args, "projectId") ?: error("projectId required")
        val title = str(args, "title") ?: error("title required")
        val brief = str(args, "brief") ?: error("brief required")
        val agentName = str(args, "agent")
        val agent = agentName?.let { name ->
            AgentKind.entries.firstOrNull {
                it.name.equals(name, ignoreCase = true) ||
                    it.cliName.equals(name, ignoreCase = true)
            }
        } ?: AgentKind.Codex
        val id = projectWorkflows.saveSpec(
            ProjectSpecDraft(
                projectId = projectId,
                title = title,
                brief = brief,
                profile = app.andy.model.ProjectAgentProfile(
                    agent = agent,
                    model = str(args, "model")?.takeIf { it.isNotBlank() },
                ),
                includeScratchpad = args["includeScratchpad"]?.jsonPrimitive?.booleanOrNull
                    ?: args["includeScratchpad"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull()
                    ?: false,
                grillMeEnabled = args["grillMeEnabled"]?.jsonPrimitive?.booleanOrNull
                    ?: args["grillMeEnabled"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull()
                    ?: false,
                taskId = str(args, "taskId")?.takeIf { it.isNotBlank() },
            ),
        )
        textResult("""{"ok":true,"taskId":"$id"}""")
    }

    register(
        name = "workflow.run_spec",
        description = "Run a project spec workflow task",
        properties = mapOf(
            "taskId" to buildJsonObject { put("type", "string") },
            "revisionRequest" to buildJsonObject { put("type", "string") },
        ),
        required = listOf("taskId"),
    ) { args ->
        val id = str(args, "taskId") ?: error("taskId required")
        projectWorkflows.runSpec(id, str(args, "revisionRequest"))
        textResult("""{"ok":true,"taskId":"$id"}""")
    }

    register(
        name = "workflow.start_build",
        description = "Start a project build-pair workflow",
        properties = mapOf(
            "buildTaskId" to buildJsonObject { put("type", "string") },
        ),
        required = listOf("buildTaskId"),
    ) { args ->
        val id = str(args, "buildTaskId") ?: error("buildTaskId required")
        projectWorkflows.startBuildPair(id)
        textResult("""{"ok":true,"buildTaskId":"$id"}""")
    }

    registerAutomationTools(automations, agentRuns, callerTaskId)
    registerKanbanTools(kanban)

    register(
        name = "chat.attachment_begin",
        description = "Begin a chunked managed text-attachment upload. Pass the returned uploadId to append/commit.",
        properties = mapOf(
            "displayName" to buildJsonObject { put("type", "string") },
            "byteCount" to buildJsonObject { put("type", "number") },
            "sha256" to buildJsonObject { put("type", "string") },
            "mediaType" to buildJsonObject { put("type", "string") },
            "draftKey" to buildJsonObject { put("type", "string") },
        ),
        required = listOf("displayName", "byteCount", "sha256"),
    ) { args ->
        val displayName = str(args, "displayName") ?: error("displayName required")
        val byteCount = args["byteCount"]?.jsonPrimitive?.longOrNull
            ?: error("byteCount required")
        val sha256 = str(args, "sha256") ?: error("sha256 required")
        val session = chatAttachments.beginUpload(
            displayName = displayName,
            byteCount = byteCount,
            sha256 = sha256,
            mediaType = str(args, "mediaType") ?: "text/plain; charset=utf-8",
            draftKey = str(args, "draftKey"),
        ).getOrElse { error(it.message ?: "begin upload failed") }
        textResult(
            buildJsonObject {
                put("uploadId", session.uploadId)
                put("displayName", session.displayName)
                put("expectedBytes", session.expectedBytes)
                put("expectedSha256", session.expectedSha256)
            }.toString(),
        )
    }

    register(
        name = "chat.attachment_append",
        description = "Append a Base64 chunk to an in-progress managed text-attachment upload.",
        properties = mapOf(
            "uploadId" to buildJsonObject { put("type", "string") },
            "sequence" to buildJsonObject { put("type", "number") },
            "base64Chunk" to buildJsonObject { put("type", "string") },
        ),
        required = listOf("uploadId", "sequence", "base64Chunk"),
    ) { args ->
        val uploadId = str(args, "uploadId") ?: error("uploadId required")
        val sequence = args["sequence"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
            ?: args["sequence"]?.jsonPrimitive?.longOrNull?.toInt()
            ?: error("sequence required")
        val chunk = str(args, "base64Chunk") ?: error("base64Chunk required")
        chatAttachments.appendUploadChunk(uploadId, sequence, chunk)
            .getOrElse { error(it.message ?: "append failed") }
        textResult("""{"ok":true,"uploadId":"$uploadId","sequence":$sequence}""")
    }

    register(
        name = "chat.attachment_commit",
        description = "Finalize a managed text-attachment upload and return its descriptor.",
        properties = mapOf(
            "uploadId" to buildJsonObject { put("type", "string") },
        ),
        required = listOf("uploadId"),
    ) { args ->
        val uploadId = str(args, "uploadId") ?: error("uploadId required")
        val attachment = chatAttachments.commitUpload(uploadId)
            .getOrElse { error(it.message ?: "commit failed") }
        textResult(attachmentDescriptorJson(attachment).toString())
    }

    register(
        name = "chat.attachment_cancel",
        description = "Cancel an in-progress managed text-attachment upload, or discard a committed-but-unsent staged attachment, deleting its bytes.",
        properties = mapOf(
            "uploadId" to buildJsonObject { put("type", "string") },
        ),
        required = listOf("uploadId"),
    ) { args ->
        val uploadId = str(args, "uploadId") ?: error("uploadId required")
        val cancelled = chatAttachments.cancelUpload(uploadId)
        textResult("""{"ok":$cancelled,"uploadId":"$uploadId"}""")
    }
}

/** Wire form of a provider quota for MCP clients (e.g. the Desktop daemon-client quota panel). */
private fun AgentProviderQuota.toJsonObject(): JsonObject = buildJsonObject {
    put("updatedAtMillis", updatedAtMillis)
    put("source", source.name)
    accountLabel?.let { put("accountLabel", it) }
    lifetimeTokens?.let { put("lifetimeTokens", it) }
    put(
        "windows",
        buildJsonArray {
            windows.forEach { window ->
                add(
                    buildJsonObject {
                        put("label", window.label)
                        window.remainingFraction?.let { put("remainingFraction", it) }
                        window.resetAtMillis?.let { put("resetAtMillis", it) }
                        window.detail?.let { put("detail", it) }
                    },
                )
            }
        },
    )
    if (providerTokenDays.isNotEmpty()) {
        put("providerTokenDays", buildJsonArray { providerTokenDays.forEach { add(JsonPrimitive(it)) } })
    }
}

/**
 * When `chat.start` omits autonomy, prefer the orchestrating parent's permission
 * dial (explicit sandboxMode wins) so andy-loop / handoff workers match the
 * parent's permissions chip. Explicit `autonomy` always wins; missing parent
 * falls back to Standard.
 */
internal fun inheritedAutonomy(
    agentRuns: AgentRunService,
    explicitCallerTaskId: String?,
    sessionCallerTaskId: String?,
): AgentAutonomy {
    return inheritedParentTask(agentRuns, explicitCallerTaskId, sessionCallerTaskId)?.permissionAutonomy()
        ?: AgentAutonomy.Standard
}

/** Wire shape shared by [chat.list] and [chat.status] for pending permission / ask-user. */
internal fun userInputRequestJson(request: AgentUserInputRequest): JsonObject =
    buildJsonObject {
        put("id", request.id)
        put("origin", request.origin.name)
        put(
            "questions",
            buildJsonArray {
                request.questions.forEach { question ->
                    add(
                        buildJsonObject {
                            put("id", question.id)
                            put("header", question.header)
                            put("question", question.question)
                            put("allowFreeform", question.allowFreeform)
                            put("multiSelect", question.multiSelect)
                            put(
                                "options",
                                buildJsonArray {
                                    question.options.forEach { option ->
                                        add(
                                            buildJsonObject {
                                                put("label", option.label)
                                                put("description", option.description)
                                            },
                                        )
                                    }
                                },
                            )
                        },
                    )
                }
            },
        )
    }

/** Resolves the task that owns an MCP session, preferring an explicit caller id. */
internal fun inheritedParentTask(
    agentRuns: AgentRunService,
    explicitCallerTaskId: String?,
    sessionCallerTaskId: String?,
): AgentTask? {
    val parentId = explicitCallerTaskId?.takeIf { it.isNotBlank() }
        ?: sessionCallerTaskId?.takeIf { it.isNotBlank() }
        ?: return null
    return agentRuns.tasks.value.firstOrNull { it.id == parentId }
}

/** Tool names added by [registerAgentProjectTools]. */
fun agentProjectToolNames(): List<String> = listOf(
    "chat.list",
    "chat.composer_options",
    "chat.refresh_providers",
    "chat.events",
    "chat.provider_preferences",
    "chat.set_provider_lane",
    "chat.subscribe",
    "chat.start",
    "chat.stop",
    "chat.mark_read",
    "chat.set_viewing",
    "chat.set_app_focus",
    "chat.mark_unread",
    "chat.archive",
    "chat.unarchive",
    "chat.reconcile",
    "chat.delete",
    "chat.resume",
    "chat.queue_follow_up",
    "chat.attachment_begin",
    "chat.attachment_append",
    "chat.attachment_commit",
    "chat.attachment_cancel",
    "chat.remove_queued_follow_up",
    "chat.send_queued_follow_up",
    "chat.send_next_queued_follow_up",
    "chat.update_plan_mode",
    "chat.set_mode",
    "chat.respond",
    "chat.status",
    "chat.await",
    "agent_status",
    "chat.attach_command",
    "chat.reattach",
    "host.list",
    "host.projects",
    "host.mcp_call",
    "host.exec",
    "project.list",
    "workflow.save_spec",
    "workflow.run_spec",
    "workflow.start_build",
) + automationToolNames() + kanbanToolNames()

private fun KnownHost.toMcpJson(): JsonObject = buildJsonObject {
    put("token", token)
    put("displayName", displayName)
    put("sshTarget", sshTarget)
    address?.let { put("address", it) }
    user?.let { put("user", it) }
    port?.let { put("port", it) }
    os?.let { put("os", it) }
    put(
        "sources",
        buildJsonArray {
            sources.forEach { add(JsonPrimitive(it.name)) }
        },
    )
}
