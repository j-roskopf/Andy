package app.andy.desktop.service.webchat

import app.andy.desktop.service.firstChangedEventIndex
import app.andy.desktop.service.agents.providerAuthRecoveryJson
import app.andy.domain.excludingTemporary
import app.andy.desktop.service.toWire
import app.andy.model.AgentAutonomy
import app.andy.model.AgentEvent
import app.andy.model.AgentKind
import app.andy.model.AgentLaneKind
import app.andy.model.AgentModelCatalog
import app.andy.model.AgentStatus
import app.andy.model.AgentTask
import app.andy.model.AgentTaskDraft
import app.andy.model.IMPLEMENT_PLAN_PROMPT
import app.andy.model.LocalAgentRuntime
import app.andy.model.ProjectWorkflowStage
import app.andy.model.acpSupported
import app.andy.model.composerSkillsForSlashMenu
import app.andy.model.hasVendorCli
import app.andy.model.isAndyOrchestrationSkillName
import app.andy.model.isModelBackend
import app.andy.model.localModelIdWithoutProviderPrefix
import app.andy.model.localModelLaunchError
import app.andy.model.mergedComposerSlashCommands
import app.andy.model.parseLocalAgentRuntime
import app.andy.model.prefixedLocalModelId
import app.andy.model.providerLoginInstructions
import app.andy.model.providerLoginOpenedMessage
import app.andy.model.providerLoginRemoteInstructions
import app.andy.model.runtimeKind
import app.andy.model.selectReferencedSkills
import app.andy.model.WorkspaceState
import app.andy.service.ActionConfigStore
import app.andy.service.AgentRunService
import app.andy.service.ChatAttachmentService
import app.andy.service.ProjectWorkflowService
import app.andy.service.WorkspaceStore
import app.andy.desktop.service.parseAttachmentsArg
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.call
import io.ktor.server.http.content.staticResources
import io.ktor.server.request.contentLength
import io.ktor.server.request.receiveChannel
import io.ktor.utils.io.readRemaining
import kotlinx.io.readByteArray
import io.ktor.server.response.respondText
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.send
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

private val WebChatJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }
private const val WebChatMaxBodyBytes = 1_048_576L

private suspend fun io.ktor.server.application.ApplicationCall.receiveBoundedText(maxBytes: Long): String? {
    if ((request.contentLength() ?: 0L) > maxBytes) return null
    val channel = receiveChannel()
    val bytes = channel.readRemaining(maxBytes + 1).readByteArray()
    if (bytes.size > maxBytes) return null
    return bytes.decodeToString()
}

private suspend fun io.ktor.server.application.ApplicationCall.receiveJsonObject(): JsonObject? {
    val bodyText = receiveBoundedText(WebChatMaxBodyBytes) ?: return null
    return runCatching { WebChatJson.parseToJsonElement(bodyText).jsonObject }.getOrNull()
}

/** Strict string field: rejects arrays/objects/non-string primitives so handlers return 4xx, not 500. */
private fun JsonObject.requiredString(name: String): String? {
    val el = this[name] ?: return null
    return el.asJsonStringOrNull()
}

private fun JsonElement.asJsonStringOrNull(): String? {
    val prim = this as? JsonPrimitive ?: return null
    if (!prim.isString) return null
    return prim.content
}

private suspend fun io.ktor.server.application.ApplicationCall.respondJsonError(
    status: HttpStatusCode,
    message: String,
) {
    respondText(
        buildJsonObject { put("error", message) }.toString(),
        ContentType.Application.Json,
        status,
    )
}

internal fun Application.installWebChatRoutes(
    agentRuns: () -> AgentRunService?,
    projectWorkflows: () -> ProjectWorkflowService? = { null },
    actionConfig: () -> ActionConfigStore? = { null },
    workspaceStore: () -> WorkspaceStore? = { null },
    chatAttachments: () -> ChatAttachmentService? = { null },
    push: WebPushService,
    attention: AttentionHub = AttentionHub(),
    networkAccess: NetworkAccessWebConfig = NetworkAccessWebConfig(),
) {
    suspend fun resolveProjectDirectory(projectId: String?): String? =
        projectId?.trim()?.takeIf { it.isNotBlank() }?.let { id ->
            try {
                projectWorkflows()?.projectContextDir(id)
            } catch (_: Exception) {
                null
            } ?: try {
                actionConfig()?.load()?.projects?.firstOrNull { it.id == id }?.contextDir
            } catch (_: Exception) {
                null
            }
        }?.takeIf { it.isNotBlank() }

    routing {
        // API first so unknown /api paths never fall through to the SPA index.html default.
        route("/api") {
            post("/auth/login") {
                val remote = call.remotePeerAddress()
                if (networkAccess.loginLimiter.isBlocked(remote)) {
                    return@post call.respondJsonError(
                        HttpStatusCode.TooManyRequests,
                        "too many failed login attempts",
                    )
                }
                val body = call.receiveJsonObject()
                    ?: return@post call.respondJsonError(HttpStatusCode.BadRequest, "invalid json")
                val code = body.requiredString("code")?.trim().orEmpty()
                val master = body.requiredString("token")?.trim().orEmpty()
                // Verify verbatim: desktop Settings hashes the exact entered password (no trim),
                // and clients send it raw. Trimming here would lock out passwords with spaces.
                val password = body.requiredString("password").orEmpty()
                val expectedMaster = networkAccess.masterTokenProvider().trim()
                val passwordHash = networkAccess.masterPasswordHashProvider().trim()
                val sessionToken = when {
                    code.isNotEmpty() -> networkAccess.sessionStore.exchangeLoginCode(code)
                    password.isNotEmpty() ->
                        networkAccess.sessionStore.exchangeMasterPassword(password, passwordHash)
                    master.isNotEmpty() && expectedMaster.isNotEmpty() ->
                        networkAccess.sessionStore.exchangeMasterToken(master, expectedMaster)
                    else -> null
                }
                if (sessionToken == null) {
                    networkAccess.loginLimiter.recordFailure(remote)
                    return@post call.respondJsonError(HttpStatusCode.Unauthorized, "invalid or expired login")
                }
                networkAccess.loginLimiter.resetKey(remote)
                val expiresAtMillis = System.currentTimeMillis() + networkAccess.sessionTtlMillis
                call.respondText(
                    buildJsonObject {
                        put("sessionToken", sessionToken)
                        put("expiresAtMillis", expiresAtMillis)
                        put("scope", "full")
                    }.toString(),
                    ContentType.Application.Json,
                )
            }

            get("/settings/transcript") {
                val store = workspaceStore()
                    ?: return@get call.respondJsonError(
                        HttpStatusCode.ServiceUnavailable,
                        "workspace unavailable",
                    )
                val state = runCatching { store.load() }.getOrElse { WorkspaceState() }
                call.respondText(
                    state.toTranscriptSettingsJson().toString(),
                    ContentType.Application.Json,
                )
            }

            patch("/settings/transcript") {
                val store = workspaceStore()
                    ?: return@patch call.respondJsonError(
                        HttpStatusCode.ServiceUnavailable,
                        "workspace unavailable",
                    )
                val body = call.receiveJsonObject()
                    ?: return@patch call.respondJsonError(HttpStatusCode.BadRequest, "invalid json")
                val next = store.update { current ->
                    current.copy(
                        agentTranscriptAutoExpandThinking = body.optionalBoolean("showThinkingOnTimeline")
                            ?: current.agentTranscriptAutoExpandThinking,
                        agentTranscriptAutoExpandTools = body.optionalBoolean("autoExpandToolSections")
                            ?: current.agentTranscriptAutoExpandTools,
                        agentTranscriptCollapseActivityBlocks = body.optionalBoolean("collapseActivityBetweenMessages")
                            ?: current.agentTranscriptCollapseActivityBlocks,
                    )
                }
                call.respondText(
                    next.toTranscriptSettingsJson().toString(),
                    ContentType.Application.Json,
                )
            }

            get("/agents") {
                call.respondText(
                    buildJsonArray {
                        AgentKind.entries.forEach { agent ->
                            add(
                                buildJsonObject {
                                    put("id", agent.name)
                                    put("label", agent.label)
                                    put("cliName", agent.cliName)
                                    put("webChat", agent.acpSupported)
                                },
                            )
                        }
                    }.toString(),
                    ContentType.Application.Json,
                )
            }

            get("/models") {
                val agents = agentRuns()
                    ?: return@get call.respondJsonError(
                        HttpStatusCode.ServiceUnavailable,
                        "agent services unavailable",
                    )
                val agentName = call.request.queryParameters["agent"].orEmpty().trim()
                val agent = AgentKind.entries.firstOrNull {
                    it.name.equals(agentName, ignoreCase = true) ||
                        it.cliName.equals(agentName, ignoreCase = true)
                } ?: return@get call.respondJsonError(HttpStatusCode.BadRequest, "unknown agent: $agentName")
                if (!agent.acpSupported) {
                    return@get call.respondJsonError(
                        HttpStatusCode.BadRequest,
                        "agent must be ACP-lane (ClaudeCode, Codex, Cursor, OpenCode, Pi, Goose, Ollama, LMStudio, OpenRouter)",
                    )
                }
                val discovered = agents.providerModels.value
                val options = discovered[agent].orEmpty().ifEmpty { AgentModelCatalog.options(agent) }
                val defaults = agents.providerDefaults.value[agent]
                val defaultModel = defaults?.model?.let { raw ->
                    if (agent.isModelBackend) {
                        localModelIdWithoutProviderPrefix(agent, raw)
                    } else {
                        AgentModelCatalog.option(agent, raw, discovered)?.id ?: raw
                    }
                }
                val defaultRuntime = if (agent.isModelBackend) {
                    (defaults?.localRuntime ?: LocalAgentRuntime.OpenCode).name
                } else {
                    null
                }
                call.respondText(
                    buildJsonObject {
                        put("agent", agent.name)
                        put("requiresModel", agent.isModelBackend)
                        if (defaultModel != null) put("defaultModel", defaultModel) else put("defaultModel", JsonNull)
                        if (defaultRuntime != null) put("defaultRuntime", defaultRuntime)
                        putJsonArray("models") {
                            if (agent.hasVendorCli) {
                                add(
                                    buildJsonObject {
                                        put("id", "")
                                        put("label", "Provider default")
                                    },
                                )
                            }
                            val seen = mutableSetOf<String>()
                            options.forEach { opt ->
                                val id = if (agent.isModelBackend) {
                                    localModelIdWithoutProviderPrefix(agent, opt.id)
                                } else {
                                    opt.id
                                }
                                if (!seen.add(id)) return@forEach
                                add(
                                    buildJsonObject {
                                        put("id", id)
                                        put("label", opt.label)
                                    },
                                )
                            }
                            if (!defaultModel.isNullOrBlank() && seen.add(defaultModel)) {
                                add(
                                    buildJsonObject {
                                        put("id", defaultModel)
                                        put("label", defaultModel)
                                    },
                                )
                            }
                        }
                    }.toString(),
                    ContentType.Application.Json,
                )
            }

            get("/chats") {
                val agents = agentRuns()
                    ?: return@get call.respondText(
                        """{"error":"agent services unavailable"}""",
                        status = HttpStatusCode.ServiceUnavailable,
                    )
                // Temporary chats never leave this desktop session — see excludingTemporary.
                // ACP chats are fully interactive; Terminal chats appear only while they need
                // a decision (grill-me / question.json) so mobile+web can answer them.
                val includeArchived = call.request.queryParameters["includeArchived"]
                    ?.toBooleanStrictOrNull() == true
                val chats = agents.tasks.value.excludingTemporary()
                    .filter { (includeArchived || !it.archived) && it.isNetworkAccessVisible() }
                    .sortedByDescending { it.createdAtMillis }
                call.respondText(buildJsonArray { chats.forEach { add(it.toChatJson()) } }.toString(), ContentType.Application.Json)
            }

            get("/projects") {
                val configured = try {
                    actionConfig()?.load()?.projects.orEmpty()
                } catch (_: Exception) {
                    emptyList()
                }
                val byId = linkedMapOf<String, Triple<String, String, String>>()
                for (project in configured.sortedBy { it.name.lowercase() }) {
                    byId[project.id] = Triple(project.id, project.name, project.contextDir)
                }
                val workflows = projectWorkflows()
                if (workflows != null) {
                    for (id in workflows.projects.value.keys.sorted()) {
                        if (id.isBlank() || byId.containsKey(id)) continue
                        val directory = try {
                            workflows.projectContextDir(id).orEmpty()
                        } catch (_: Exception) {
                            ""
                        }
                        byId[id] = Triple(id, id, directory)
                    }
                }
                call.respondText(
                    buildJsonArray {
                        byId.values.forEach { (id, name, _) ->
                            add(
                                buildJsonObject {
                                    put("id", id)
                                    put("name", name)
                                },
                            )
                        }
                    }.toString(),
                    ContentType.Application.Json,
                )
            }

            get("/hosts") {
                val agents = agentRuns()
                    ?: return@get call.respondJsonError(
                        HttpStatusCode.ServiceUnavailable,
                        "agent services unavailable",
                    )
                val refresh = call.request.queryParameters["refresh"]?.toBooleanStrictOrNull() == true
                val hosts = agents.loadKnownHosts(forceRefresh = refresh)
                call.respondText(
                    buildJsonArray {
                        hosts.forEach { host ->
                            add(
                                buildJsonObject {
                                    put("token", host.token)
                                    put("displayName", host.displayName)
                                    put("sshTarget", host.sshTarget)
                                    host.address?.let { put("address", it) }
                                    host.user?.let { put("user", it) }
                                    host.port?.let { put("port", it) }
                                    host.os?.let { put("os", it) }
                                    putJsonArray("sources") {
                                        host.sources.forEach { add(JsonPrimitive(it.name)) }
                                    }
                                },
                            )
                        }
                    }.toString(),
                    ContentType.Application.Json,
                )
            }

            get("/slash-commands") {
                val agents = agentRuns()
                    ?: return@get call.respondText(
                        """{"error":"agent services unavailable"}""",
                        status = HttpStatusCode.ServiceUnavailable,
                    )
                val agentName = call.request.queryParameters["agent"].orEmpty().trim()
                val directory = call.request.queryParameters["directory"]?.trim()?.takeIf { it.isNotBlank() }
                val projectId = call.request.queryParameters["projectId"]?.trim()?.takeIf { it.isNotBlank() }
                val chatTaskId = call.request.queryParameters["taskId"]?.trim()?.takeIf { it.isNotBlank() }
                val agent = AgentKind.entries.firstOrNull {
                    it.name.equals(agentName, ignoreCase = true) ||
                        it.cliName.equals(agentName, ignoreCase = true)
                } ?: return@get call.respondJsonError(HttpStatusCode.BadRequest, "unknown agent: $agentName")
                if (!agent.acpSupported) {
                    return@get call.respondJsonError(
                        HttpStatusCode.BadRequest,
                        "agent must be ACP-lane (ClaudeCode, Codex, Cursor, OpenCode, Pi, Goose, Ollama, LMStudio, OpenRouter)",
                    )
                }
                // An existing chat keeps the runtime (and worktree) it was started with, so the
                // menu must match what the reply route resolves for the same task.
                val chatTask = chatTaskId?.let { id -> agents.tasks.value.firstOrNull { it.id == id } }
                val runtime = parseLocalAgentRuntime(call.request.queryParameters["runtime"]?.trim())
                    ?: chatTask?.localRuntime
                    ?: if (agent.isModelBackend) {
                        agents.providerDefaults.value[agent]?.localRuntime ?: LocalAgentRuntime.OpenCode
                    } else {
                        null
                    }
                val runtimeKind = agent.runtimeKind(runtime)
                val resolvedDirectory = directory
                    ?: chatTask?.let { it.worktreePath ?: it.cwd }?.takeIf { it.isNotBlank() }
                    ?: resolveProjectDirectory(projectId)
                agents.refreshSlashCommands(runtimeKind, resolvedDirectory)
                val provider = agents.slashCommands(runtimeKind, resolvedDirectory).value
                val merged = mergedComposerSlashCommands(runtimeKind, provider)
                val skills = composerSkillsForSlashMenu(
                    skills = agents.loadSkills(runtimeKind, resolvedDirectory),
                    commands = merged,
                )
                call.respondText(
                    buildJsonArray {
                        merged.forEach { command ->
                            add(
                                buildJsonObject {
                                    put("name", command.name)
                                    put("description", command.description)
                                    put("kind", "command")
                                },
                            )
                        }
                        skills.forEach { skill ->
                            add(
                                buildJsonObject {
                                    put("name", skill.name)
                                    put("description", skill.description)
                                    put("kind", "skill")
                                },
                            )
                        }
                    }.toString(),
                    ContentType.Application.Json,
                )
            }

            get("/chats/recent-directories") {
                // Web clients resolve projects by id — raw filesystem paths are desktop-only.
                call.respondText("[]", ContentType.Application.Json)
            }

            get("/chats/{id}") {
                val agents = agentRuns()
                    ?: return@get call.respondText(
                        """{"error":"agent services unavailable"}""",
                        status = HttpStatusCode.ServiceUnavailable,
                    )
                val id = call.parameters["id"].orEmpty()
                val task = agents.tasks.value.excludingTemporary().firstOrNull { it.id == id }
                    ?: return@get call.respondText(
                        """{"error":"chat not found"}""",
                        status = HttpStatusCode.NotFound,
                    )
                if (!task.isNetworkAccessVisible()) {
                    return@get call.respondText(
                        """{"error":"this chat isn't supported in the web client yet — use `andy attach` over SSH"}""",
                        status = HttpStatusCode.Conflict,
                    )
                }
                val events = agents.events(id).value
                val body = buildJsonObject {
                    put("chat", task.toChatJson())
                    putJsonArray("events") { events.forEach { add(it.toWire()) } }
                }
                call.respondText(body.toString(), ContentType.Application.Json)
            }

            post("/chats/{id}/reply") {
                val agents = agentRuns()
                    ?: return@post call.respondJsonError(
                        HttpStatusCode.ServiceUnavailable,
                        "agent services unavailable",
                    )
                val id = call.parameters["id"].orEmpty()
                val task = agents.tasks.value.excludingTemporary().firstOrNull { it.id == id }
                    ?: return@post call.respondJsonError(HttpStatusCode.NotFound, "chat not found")
                if (task.lane != AgentLaneKind.Acp) {
                    return@post call.respondJsonError(
                        HttpStatusCode.Conflict,
                        if (task.userInputRequest != null) {
                            "answer the pending decision above — follow-up chat needs an ACP-lane session"
                        } else {
                            "this chat isn't supported in the web client yet — use `andy attach` over SSH"
                        },
                    )
                }
                val body = call.receiveJsonObject()
                    ?: return@post call.respondJsonError(HttpStatusCode.BadRequest, "invalid json")
                val messageField = body["message"]
                if (messageField != null && messageField.asJsonStringOrNull() == null) {
                    return@post call.respondJsonError(HttpStatusCode.BadRequest, "message must be string")
                }
                val message = body.requiredString("message")?.trim().orEmpty()
                val attachments = when (val raw = body["attachments"]) {
                    null, JsonNull -> emptyList()
                    else -> runCatching {
                        parseAttachmentsArg(mapOf("attachments" to raw))
                    }.getOrElse {
                        return@post call.respondJsonError(
                            HttpStatusCode.BadRequest,
                            it.message ?: "invalid attachments",
                        )
                    }
                }
                if (message.isEmpty() && attachments.isEmpty()) {
                    return@post call.respondJsonError(HttpStatusCode.BadRequest, "message required")
                }
                // Await attachment materialization/upload so a missing or changed staging file is
                // reported to the caller, letting the web client keep and retry the draft. The
                // provider turn itself continues asynchronously.
                val skillDirectory = task.worktreePath ?: task.cwd
                val selectedSkills = selectReferencedSkills(
                    text = message,
                    availableSkills = agents.loadSkills(task.runtimeKind(), skillDirectory),
                )
                val prepared = agents.resumePrepared(
                    taskId = id,
                    followUp = message,
                    skills = selectedSkills,
                    attachments = attachments,
                )
                prepared.exceptionOrNull()?.let { error ->
                    return@post call.respondJsonError(
                        HttpStatusCode.BadRequest,
                        error.message ?: "failed to prepare reply attachments",
                    )
                }
                call.respondText(
                    buildJsonObject {
                        put("ok", true)
                        put("id", id)
                    }.toString(),
                    ContentType.Application.Json,
                )
            }

            post("/attachments/begin") {
                val attachments = chatAttachments()
                    ?: return@post call.respondJsonError(
                        HttpStatusCode.ServiceUnavailable,
                        "attachment service unavailable",
                    )
                val body = call.receiveJsonObject()
                    ?: return@post call.respondJsonError(HttpStatusCode.BadRequest, "invalid json")
                val displayName = body.requiredString("displayName")?.trim().orEmpty()
                val sha256 = body.requiredString("sha256")?.trim().orEmpty()
                val byteCount = body["byteCount"]?.let { el ->
                    (el as? JsonPrimitive)?.longOrNull
                        ?: el.asJsonStringOrNull()?.toLongOrNull()
                }
                if (displayName.isEmpty() || sha256.isEmpty() || byteCount == null) {
                    return@post call.respondJsonError(
                        HttpStatusCode.BadRequest,
                        "displayName, byteCount, and sha256 required",
                    )
                }
                val session = attachments.beginUpload(
                    displayName = displayName,
                    byteCount = byteCount,
                    sha256 = sha256,
                    mediaType = body.requiredString("mediaType")?.trim()
                        ?: "text/plain; charset=utf-8",
                    draftKey = body.requiredString("draftKey")?.trim(),
                ).getOrElse {
                    return@post call.respondJsonError(HttpStatusCode.BadRequest, it.message ?: "begin failed")
                }
                call.respondText(
                    buildJsonObject {
                        put("uploadId", session.uploadId)
                        put("displayName", session.displayName)
                        put("expectedBytes", session.expectedBytes)
                        put("expectedSha256", session.expectedSha256)
                    }.toString(),
                    ContentType.Application.Json,
                )
            }

            post("/attachments/{uploadId}/append") {
                val attachments = chatAttachments()
                    ?: return@post call.respondJsonError(
                        HttpStatusCode.ServiceUnavailable,
                        "attachment service unavailable",
                    )
                val uploadId = call.parameters["uploadId"].orEmpty()
                val body = call.receiveJsonObject()
                    ?: return@post call.respondJsonError(HttpStatusCode.BadRequest, "invalid json")
                val sequence = body["sequence"]?.let { el ->
                    (el as? JsonPrimitive)?.contentOrNull?.toIntOrNull()
                        ?: (el as? JsonPrimitive)?.longOrNull?.toInt()
                } ?: return@post call.respondJsonError(HttpStatusCode.BadRequest, "sequence required")
                val chunk = body.requiredString("base64Chunk").orEmpty()
                if (chunk.isEmpty()) {
                    return@post call.respondJsonError(HttpStatusCode.BadRequest, "base64Chunk required")
                }
                attachments.appendUploadChunk(uploadId, sequence, chunk).getOrElse {
                    return@post call.respondJsonError(HttpStatusCode.BadRequest, it.message ?: "append failed")
                }
                call.respondText(
                    buildJsonObject {
                        put("ok", true)
                        put("uploadId", uploadId)
                        put("sequence", sequence)
                    }.toString(),
                    ContentType.Application.Json,
                )
            }

            post("/attachments/{uploadId}/commit") {
                val attachments = chatAttachments()
                    ?: return@post call.respondJsonError(
                        HttpStatusCode.ServiceUnavailable,
                        "attachment service unavailable",
                    )
                val uploadId = call.parameters["uploadId"].orEmpty()
                val attachment = attachments.commitUpload(uploadId).getOrElse {
                    return@post call.respondJsonError(HttpStatusCode.BadRequest, it.message ?: "commit failed")
                }
                call.respondText(
                    buildJsonObject {
                        put("id", attachment.id)
                        put("displayName", attachment.displayName)
                        put("kind", attachment.kind.name)
                        put("mediaType", attachment.mediaType)
                        put("byteCount", attachment.byteCount)
                        attachment.lineCount?.let { put("lineCount", it) }
                        put("sha256", attachment.sha256)
                    }.toString(),
                    ContentType.Application.Json,
                )
            }

            post("/attachments/{uploadId}/cancel") {
                val attachments = chatAttachments()
                    ?: return@post call.respondJsonError(
                        HttpStatusCode.ServiceUnavailable,
                        "attachment service unavailable",
                    )
                val uploadId = call.parameters["uploadId"].orEmpty()
                val cancelled = attachments.cancelUpload(uploadId)
                call.respondText(
                    buildJsonObject {
                        put("ok", cancelled)
                        put("uploadId", uploadId)
                    }.toString(),
                    ContentType.Application.Json,
                )
            }

            post("/chats/{id}/provider-login") {
                val agents = agentRuns()
                    ?: return@post call.respondJsonError(
                        HttpStatusCode.ServiceUnavailable,
                        "agent services unavailable",
                    )
                val id = call.parameters["id"].orEmpty()
                val task = agents.tasks.value.excludingTemporary().firstOrNull { it.id == id }
                    ?: return@post call.respondJsonError(HttpStatusCode.NotFound, "chat not found")
                val command = agents.providerLoginCommand(task.agent)
                val result = agents.openProviderLogin(task.agent)
                call.respondText(
                    buildJsonObject {
                        put("ok", true)
                        put("agent", task.agent.name)
                        put("command", command)
                        put("opened", result.isSuccess)
                        put("instructions", providerLoginInstructions(task.agent))
                        put("remoteInstructions", providerLoginRemoteInstructions(task.agent))
                        put(
                            "message",
                            when {
                                result.isSuccess ->
                                    result.stdout.ifBlank { providerLoginOpenedMessage(task.agent) }
                                else ->
                                    result.stderr.ifBlank { "Could not open Terminal on the Andy host" }
                            },
                        )
                    }.toString(),
                    ContentType.Application.Json,
                )
            }

            post("/providers/{agent}/login") {
                val agents = agentRuns()
                    ?: return@post call.respondJsonError(
                        HttpStatusCode.ServiceUnavailable,
                        "agent services unavailable",
                    )
                val agentName = call.parameters["agent"].orEmpty()
                val agent = AgentKind.entries.firstOrNull {
                    it.name.equals(agentName, ignoreCase = true) ||
                        it.cliName.equals(agentName, ignoreCase = true)
                } ?: return@post call.respondJsonError(
                    HttpStatusCode.BadRequest,
                    "unknown agent: $agentName",
                )
                val command = agents.providerLoginCommand(agent)
                val result = agents.openProviderLogin(agent)
                call.respondText(
                    buildJsonObject {
                        put("ok", true)
                        put("agent", agent.name)
                        put("command", command)
                        put("opened", result.isSuccess)
                        put("instructions", providerLoginInstructions(agent))
                        put("remoteInstructions", providerLoginRemoteInstructions(agent))
                        put(
                            "message",
                            when {
                                result.isSuccess ->
                                    result.stdout.ifBlank { providerLoginOpenedMessage(agent) }
                                else ->
                                    result.stderr.ifBlank { "Could not open Terminal on the Andy host" }
                            },
                        )
                    }.toString(),
                    ContentType.Application.Json,
                )
            }

            post("/chats/{id}/respond") {
                val agents = agentRuns()
                    ?: return@post call.respondJsonError(
                        HttpStatusCode.ServiceUnavailable,
                        "agent services unavailable",
                    )
                val id = call.parameters["id"].orEmpty()
                val task = agents.tasks.value.excludingTemporary().firstOrNull { it.id == id }
                    ?: return@post call.respondJsonError(HttpStatusCode.NotFound, "chat not found")
                if (!task.isNetworkAccessVisible()) {
                    return@post call.respondJsonError(
                        HttpStatusCode.Conflict,
                        "this chat isn't supported in the web client yet — use `andy attach` over SSH",
                    )
                }
                val body = call.receiveJsonObject()
                    ?: return@post call.respondJsonError(HttpStatusCode.BadRequest, "invalid json")
                val requestIdField = body["requestId"]
                if (requestIdField != null && requestIdField.asJsonStringOrNull() == null) {
                    return@post call.respondJsonError(HttpStatusCode.BadRequest, "requestId must be string")
                }
                val requestId = body.requiredString("requestId")?.trim().orEmpty()
                if (requestId.isEmpty()) {
                    return@post call.respondJsonError(HttpStatusCode.BadRequest, "requestId required")
                }
                val answersEl = body["answers"]
                    ?: return@post call.respondJsonError(HttpStatusCode.BadRequest, "answers must be object")
                val answersObj = answersEl as? JsonObject
                    ?: return@post call.respondJsonError(HttpStatusCode.BadRequest, "answers must be object")
                val answers = buildMap<String, String> {
                    for ((key, value) in answersObj) {
                        val text = value.asJsonStringOrNull()
                            ?: return@post call.respondJsonError(
                                HttpStatusCode.BadRequest,
                                "answers values must be strings",
                            )
                        put(key, text)
                    }
                }
                agents.respondToUserInput(id, requestId, answers)
                call.respondText(
                    buildJsonObject {
                        put("ok", true)
                        put("id", id)
                    }.toString(),
                    ContentType.Application.Json,
                )
            }

            post("/chats/{id}/plan-mode") {
                val agents = agentRuns()
                    ?: return@post call.respondJsonError(
                        HttpStatusCode.ServiceUnavailable,
                        "agent services unavailable",
                    )
                val id = call.parameters["id"].orEmpty()
                val task = agents.tasks.value.excludingTemporary().firstOrNull { it.id == id }
                    ?: return@post call.respondJsonError(HttpStatusCode.NotFound, "chat not found")
                if (task.lane != AgentLaneKind.Acp) {
                    return@post call.respondJsonError(
                        HttpStatusCode.Conflict,
                        "plan mode requires an ACP-lane session",
                    )
                }
                val body = call.receiveJsonObject()
                    ?: return@post call.respondJsonError(HttpStatusCode.BadRequest, "invalid json")
                val planModeEl = body["planMode"]
                    ?: return@post call.respondJsonError(HttpStatusCode.BadRequest, "planMode required")
                val planMode = when (planModeEl) {
                    is JsonPrimitive -> planModeEl.booleanOrNull
                        ?: planModeEl.contentOrNull?.toBooleanStrictOrNull()
                    else -> null
                } ?: return@post call.respondJsonError(HttpStatusCode.BadRequest, "planMode must be boolean")
                agents.updatePlanMode(id, planMode)
                call.respondText(
                    buildJsonObject {
                        put("ok", true)
                        put("id", id)
                        put("planMode", planMode)
                    }.toString(),
                    ContentType.Application.Json,
                )
            }

            post("/chats/{id}/implement-plan") {
                val agents = agentRuns()
                    ?: return@post call.respondJsonError(
                        HttpStatusCode.ServiceUnavailable,
                        "agent services unavailable",
                    )
                val id = call.parameters["id"].orEmpty()
                val task = agents.tasks.value.excludingTemporary().firstOrNull { it.id == id }
                    ?: return@post call.respondJsonError(HttpStatusCode.NotFound, "chat not found")
                if (task.lane != AgentLaneKind.Acp) {
                    return@post call.respondJsonError(
                        HttpStatusCode.Conflict,
                        "implement plan requires an ACP-lane session",
                    )
                }
                if (task.workflowStage == ProjectWorkflowStage.Spec) {
                    return@post call.respondJsonError(
                        HttpStatusCode.Conflict,
                        "spec runs stay in plan mode — review the plan in Projects",
                    )
                }
                agents.updatePlanMode(id, false)
                agents.resume(id, IMPLEMENT_PLAN_PROMPT)
                call.respondText(
                    buildJsonObject {
                        put("ok", true)
                        put("id", id)
                    }.toString(),
                    ContentType.Application.Json,
                )
            }

            post("/chats/start") {
                val agents = agentRuns()
                    ?: return@post call.respondJsonError(
                        HttpStatusCode.ServiceUnavailable,
                        "agent services unavailable",
                    )
                val body = call.receiveJsonObject()
                    ?: return@post call.respondJsonError(HttpStatusCode.BadRequest, "invalid json")
                for (field in listOf("prompt", "agent", "directory", "autonomy", "title", "projectId", "model", "runtime")) {
                    val el = body[field] ?: continue
                    if (el.asJsonStringOrNull() == null && el !is JsonNull) {
                        return@post call.respondJsonError(
                            HttpStatusCode.BadRequest,
                            "$field must be string",
                        )
                    }
                }
                val prompt = body.requiredString("prompt")?.trim().orEmpty()
                val agentName = body.requiredString("agent")?.trim().orEmpty()
                val directory = body.requiredString("directory")?.trim().orEmpty()
                val autonomyName = body.requiredString("autonomy")?.trim().orEmpty()
                val title = body.requiredString("title")?.trim()
                val projectId = body.requiredString("projectId")?.trim()?.takeIf { it.isNotBlank() }
                val attachments = when (val raw = body["attachments"]) {
                    null, JsonNull -> emptyList()
                    else -> runCatching {
                        parseAttachmentsArg(mapOf("attachments" to raw))
                    }.getOrElse {
                        return@post call.respondJsonError(
                            HttpStatusCode.BadRequest,
                            it.message ?: "invalid attachments",
                        )
                    }
                }
                if (prompt.isEmpty() && attachments.isEmpty()) {
                    return@post call.respondJsonError(HttpStatusCode.BadRequest, "prompt required")
                }
                if (agentName.isEmpty()) {
                    return@post call.respondJsonError(HttpStatusCode.BadRequest, "agent required")
                }
                val agent = AgentKind.entries.firstOrNull {
                    it.name.equals(agentName, ignoreCase = true) ||
                        it.cliName.equals(agentName, ignoreCase = true)
                } ?: return@post call.respondJsonError(
                    HttpStatusCode.BadRequest,
                    "unknown agent: $agentName",
                )
                if (!agent.acpSupported) {
                    return@post call.respondJsonError(
                        HttpStatusCode.BadRequest,
                        "agent must be ACP-lane (ClaudeCode, Codex, Cursor, OpenCode, Pi, Goose, Ollama, LMStudio, OpenRouter)",
                    )
                }
                val autonomy = if (autonomyName.isBlank()) {
                    AgentAutonomy.Standard
                } else {
                    AgentAutonomy.entries.firstOrNull { it.name.equals(autonomyName, ignoreCase = true) }
                        ?: return@post call.respondJsonError(
                            HttpStatusCode.BadRequest,
                            "unknown autonomy: $autonomyName",
                        )
                }
                val resolvedDirectory = directory.takeIf { it.isNotBlank() }
                    ?: resolveProjectDirectory(projectId)
                val runtime = parseLocalAgentRuntime(body.requiredString("runtime")?.trim())
                    ?: if (agent.isModelBackend) {
                        agents.providerDefaults.value[agent]?.localRuntime ?: LocalAgentRuntime.OpenCode
                    } else {
                        null
                    }
                val model = body.requiredString("model")?.trim()?.takeIf { it.isNotBlank() }?.let { raw ->
                    if (agent.isModelBackend) prefixedLocalModelId(agent, raw) else raw
                }
                val selectedSkills = selectReferencedSkills(
                    text = prompt,
                    availableSkills = agents.loadSkills(agent.runtimeKind(runtime), resolvedDirectory),
                )
                val draft = AgentTaskDraft(
                        title = title?.takeIf { it.isNotBlank() }
                            ?: prompt.take(48).ifBlank { attachments.firstOrNull()?.displayName.orEmpty() },
                        prompt = prompt,
                        agent = agent,
                        localRuntime = runtime,
                        projectId = projectId,
                        directory = resolvedDirectory,
                        attachAndyMcp = selectedSkills.any { isAndyOrchestrationSkillName(it.name) },
                        autonomy = autonomy,
                        model = model,
                        skills = selectedSkills,
                        attachments = attachments,
                    )
                draft.localModelLaunchError()?.let { message ->
                    return@post call.respondJsonError(HttpStatusCode.BadRequest, message)
                }
                val task = agents.createAndStart(draft)
                if (task.status == AgentStatus.Error) {
                    call.respondText(
                        buildJsonObject {
                            put("error", task.errorMessage?.takeIf { it.isNotBlank() } ?: "task failed to start")
                            put("id", task.id)
                        }.toString(),
                        ContentType.Application.Json,
                        status = HttpStatusCode.BadRequest,
                    )
                } else {
                    call.respondText(
                        buildJsonObject {
                            put("id", task.id)
                            put("status", task.status?.name.orEmpty())
                        }.toString(),
                        ContentType.Application.Json,
                    )
                }
            }

            get("/push/vapid-key") {
                val key = push.publicVapidKey()
                call.respondText(
                    buildJsonObject { put("publicKey", key) }.toString(),
                    ContentType.Application.Json,
                )
            }

            post("/push/subscribe") {
                val body = call.receiveJsonObject()
                    ?: return@post call.respondJsonError(HttpStatusCode.BadRequest, "invalid json")
                val endpointField = body["endpoint"]
                if (endpointField != null && endpointField.asJsonStringOrNull() == null) {
                    return@post call.respondJsonError(HttpStatusCode.BadRequest, "endpoint must be string")
                }
                val endpoint = body.requiredString("endpoint").orEmpty()
                val keys = body["keys"] as? JsonObject
                if (body["keys"] != null && keys == null) {
                    return@post call.respondJsonError(HttpStatusCode.BadRequest, "keys must be object")
                }
                fun optionalString(obj: JsonObject, name: String): String? {
                    val el = obj[name] ?: return null
                    return el.asJsonStringOrNull()
                        ?: throw IllegalArgumentException("$name must be string")
                }
                val p256dh: String
                val auth: String
                try {
                    p256dh = (keys?.let { optionalString(it, "p256dh") })
                        ?: optionalString(body, "p256dh")
                        ?: optionalString(body, "key")
                        ?: ""
                    auth = (keys?.let { optionalString(it, "auth") })
                        ?: optionalString(body, "auth")
                        ?: ""
                } catch (error: IllegalArgumentException) {
                    return@post call.respondJsonError(
                        HttpStatusCode.BadRequest,
                        error.message ?: "invalid subscription fields",
                    )
                }
                try {
                    val fingerprint = call.attributes.getOrNull(NetworkAccessAuthFingerprintKey)
                    push.subscribe(endpoint, p256dh, auth, fingerprint)
                    call.respondText("""{"ok":true}""", ContentType.Application.Json)
                } catch (error: Exception) {
                    call.respondJsonError(
                        HttpStatusCode.BadRequest,
                        error.message?.takeIf { it.isNotBlank() } ?: "subscribe failed",
                    )
                }
            }

            delete("/push/subscribe") {
                val bodyText = call.receiveBoundedText(WebChatMaxBodyBytes).orEmpty()
                val endpoint = if (bodyText.isNotBlank()) {
                    val obj = runCatching { WebChatJson.parseToJsonElement(bodyText).jsonObject }
                        .getOrElse {
                            return@delete call.respondJsonError(HttpStatusCode.BadRequest, "invalid json")
                        }
                    val field = obj["endpoint"]
                    if (field != null && field.asJsonStringOrNull() == null) {
                        return@delete call.respondJsonError(HttpStatusCode.BadRequest, "endpoint must be string")
                    }
                    obj.requiredString("endpoint")
                } else {
                    call.request.queryParameters["endpoint"]
                }.orEmpty()
                push.unsubscribe(endpoint)
                call.respondText("""{"ok":true}""", ContentType.Application.Json)
            }

            get("/screen-helper/capabilities") {
                val payload = withContext(Dispatchers.IO) {
                    MacScreenHelperService.capabilitiesJson().toString()
                }
                call.respondText(payload, ContentType.Application.Json)
            }

            get("/screen-helper/focus") {
                val payload = withContext(Dispatchers.IO) {
                    MacScreenHelperService.focusJson().toString()
                }
                call.respondText(payload, ContentType.Application.Json)
            }

            get("/screen-helper/diagnostics") {
                val payload = withContext(Dispatchers.IO) {
                    MacScreenHelperService.diagnosticsJson().toString()
                }
                call.respondText(payload, ContentType.Application.Json)
            }

            // Keep unknown /api paths as JSON 404s — never the SPA index.html (200 HTML).
            get("{...}") {
                call.respondJsonError(HttpStatusCode.NotFound, "not found")
            }
            post("{...}") {
                call.respondJsonError(HttpStatusCode.NotFound, "not found")
            }
            patch("{...}") {
                call.respondJsonError(HttpStatusCode.NotFound, "not found")
            }
            delete("{...}") {
                call.respondJsonError(HttpStatusCode.NotFound, "not found")
            }
        }

        webSocket("/ws/screen-helper/focus") {
            if (call.attributes.getOrNull(NetworkAccessWsScopeRejectedKey) == true) {
                close(CloseReason(NetworkAccessScopeFailureCloseCode.toShort(), "forbidden"))
                return@webSocket
            }
            if (call.attributes.getOrNull(NetworkAccessWsAuthRejectedKey) == true) {
                close(CloseReason(NetworkAccessAuthFailureCloseCode.toShort(), "unauthorized"))
                return@webSocket
            }
            send(Frame.Text("""{"ok":true,"stream":"screen-focus"}"""))
            try {
                var lastPayload: String? = null
                while (isActive) {
                    val payload = withContext(Dispatchers.IO) {
                        MacScreenHelperService.focusJson().toString()
                    }
                    if (payload != lastPayload) {
                        lastPayload = payload
                        send(Frame.Text(payload))
                    }
                    delay(250)
                }
            } catch (_: Exception) {
                close(CloseReason(CloseReason.Codes.NORMAL, "closed"))
            }
        }

        webSocket("/ws/attention") {
            if (call.attributes.getOrNull(NetworkAccessWsScopeRejectedKey) == true) {
                close(
                    CloseReason(
                        NetworkAccessScopeFailureCloseCode.toShort(),
                        "forbidden",
                    ),
                )
                return@webSocket
            }
            if (call.attributes.getOrNull(NetworkAccessWsAuthRejectedKey) == true) {
                close(
                    CloseReason(
                        NetworkAccessAuthFailureCloseCode.toShort(),
                        "unauthorized",
                    ),
                )
                return@webSocket
            }
            // Ready frame so clients know auth succeeded before the first attention event.
            send(Frame.Text("""{"ok":true,"stream":"attention"}"""))
            try {
                attention.events.collect { event ->
                    send(Frame.Text(AttentionHub.toWireJson(event)))
                }
            } catch (_: Exception) {
                close(CloseReason(CloseReason.Codes.PROTOCOL_ERROR, "stream error"))
            }
        }

        webSocket("/ws/chats/{id}") {
            if (call.attributes.getOrNull(NetworkAccessWsScopeRejectedKey) == true) {
                close(
                    CloseReason(
                        NetworkAccessScopeFailureCloseCode.toShort(),
                        "forbidden",
                    ),
                )
                return@webSocket
            }
            if (call.attributes.getOrNull(NetworkAccessWsAuthRejectedKey) == true) {
                close(
                    CloseReason(
                        NetworkAccessAuthFailureCloseCode.toShort(),
                        "unauthorized",
                    ),
                )
                return@webSocket
            }
            val agents = agentRuns()
            if (agents == null) {
                close(CloseReason(CloseReason.Codes.TRY_AGAIN_LATER, "agent services unavailable"))
                return@webSocket
            }
            val id = call.parameters["id"].orEmpty()
            val task = agents.tasks.value.excludingTemporary().firstOrNull { it.id == id }
            if (task == null) {
                close(CloseReason(CloseReason.Codes.CANNOT_ACCEPT, "chat not found"))
                return@webSocket
            }
            if (!task.isNetworkAccessVisible()) {
                close(CloseReason(CloseReason.Codes.CANNOT_ACCEPT, "terminal-lane unsupported"))
                return@webSocket
            }

            var lastSent: List<AgentEvent> = emptyList()
            var sawInitial = false

            suspend fun pushBatch(
                events: List<AgentEvent>,
                done: Boolean = false,
                error: String? = null,
                replaceFrom: Int? = null,
                terminalStatus: String? = null,
            ) {
                val currentTask = agents.tasks.value.excludingTemporary().firstOrNull { it.id == id }
                val payload = buildJsonObject {
                    put("taskId", id)
                    putJsonArray("events") { events.forEach { add(it.toWire()) } }
                    if (replaceFrom != null) put("replaceFrom", replaceFrom)
                    if (done) put("done", true)
                    if (error != null) put("error", error)
                    if (terminalStatus != null) put("terminalStatus", terminalStatus)
                    // Keep remote clients in sync on status / planMode / input prompts.
                    if (currentTask != null) {
                        put("chat", currentTask.toChatJson())
                    }
                    // Include pending user-input so the client can render approve/deny UI.
                    currentTask?.userInputRequest?.let { request ->
                        putJsonObject("userInputRequest") {
                            put("id", request.id)
                            put("origin", request.origin.name)
                            putJsonArray("questions") {
                                request.questions.forEach { question ->
                                    add(
                                        buildJsonObject {
                                            put("id", question.id)
                                            put("header", question.header)
                                            put("question", question.question)
                                            put("allowFreeform", question.allowFreeform)
                                            put("multiSelect", question.multiSelect)
                                            putJsonArray("options") {
                                                question.options.forEach { option ->
                                                    add(
                                                        buildJsonObject {
                                                            put("label", option.label)
                                                            put("description", option.description)
                                                        },
                                                    )
                                                }
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    } ?: put("userInputRequest", JsonNull)
                }
                send(Frame.Text(payload.toString()))
            }

            try {
                val eventsFlow = agents.events(id)
                val taskFlow = agents.tasks
                    .map { list -> list.excludingTemporary().firstOrNull { it.id == id } }
                    .distinctUntilChanged()
                // Keep the socket open after Done/Error so follow-up replies can stream
                // without a reconnect. Only close when the chat is deleted/gone.
                var lastTerminalStatus: String? = null
                combine(eventsFlow, taskFlow) { snapshot, current -> snapshot to current }
                    .collect { (snapshot, current) ->
                        val diffFrom = firstChangedEventIndex(lastSent, snapshot)
                        if (!sawInitial) {
                            // replaceFrom=0 so clients that already loaded REST history
                            // replace rather than append (avoids a duplicated transcript).
                            pushBatch(snapshot, replaceFrom = 0)
                            lastSent = snapshot.toList()
                            sawInitial = true
                        } else if (diffFrom != null) {
                            pushBatch(snapshot.subList(diffFrom, snapshot.size), replaceFrom = diffFrom)
                            lastSent = snapshot.toList()
                        } else {
                            // Still push when only userInputRequest / status changes.
                            pushBatch(emptyList())
                        }

                        if (current == null) {
                            pushBatch(emptyList(), done = true, error = "chat no longer exists", terminalStatus = "gone")
                            close(CloseReason(CloseReason.Codes.NORMAL, "gone"))
                            return@collect
                        }
                        if (current.status == AgentStatus.Done || current.status == AgentStatus.Error) {
                            val terminal = if (current.status == AgentStatus.Error) "error" else "terminal"
                            if (lastTerminalStatus != terminal) {
                                val finalSnapshot = eventsFlow.value
                                val finalDiff = firstChangedEventIndex(lastSent, finalSnapshot)
                                if (finalDiff != null) {
                                    pushBatch(
                                        finalSnapshot.subList(finalDiff, finalSnapshot.size),
                                        replaceFrom = finalDiff,
                                    )
                                    lastSent = finalSnapshot.toList()
                                }
                                pushBatch(emptyList(), done = true, terminalStatus = terminal)
                                lastTerminalStatus = terminal
                            }
                        } else {
                            lastTerminalStatus = null
                        }
                    }
            } catch (_: Exception) {
                close(CloseReason(CloseReason.Codes.PROTOCOL_ERROR, "stream error"))
            }
        }

        staticResources("/", "webchat") {
            default("index.html")
        }
    }
}

private fun app.andy.model.AgentTask.isNetworkAccessVisible(): Boolean =
    lane == AgentLaneKind.Acp || userInputRequest != null

private fun app.andy.model.AgentTask.toChatJson(): JsonObject = buildJsonObject {
    put("id", id)
    put("title", title)
    put("prompt", prompt)
    put("agent", agent.name)
    put("lane", lane.name)
    put("status", status?.name.orEmpty())
    put("projectId", projectId.orEmpty())
    put("autonomy", autonomy.name)
    put("planMode", planMode)
    put("workflowStage", workflowStage?.name.orEmpty())
    put("unread", unread)
    put("archived", archived)
    put("createdAtMillis", createdAtMillis)
    put("startedAtMillis", startedAtMillis ?: 0L)
    put("finishedAtMillis", finishedAtMillis ?: 0L)
    put("resumable", resumable)
    put("errorMessage", errorMessage.orEmpty())
    // Always emit so WebSocket `Object.assign` merges clear stale recovery metadata after sign-in.
    put("providerAuthRecovery", providerAuthRecoveryJson() ?: JsonNull)
    userInputRequest?.let { request ->
        putJsonObject("userInputRequest") {
            put("id", request.id)
            put("origin", request.origin.name)
            putJsonArray("questions") {
                request.questions.forEach { question ->
                    add(
                        buildJsonObject {
                            put("id", question.id)
                            put("header", question.header)
                            put("question", question.question)
                            put("allowFreeform", question.allowFreeform)
                            put("multiSelect", question.multiSelect)
                            putJsonArray("options") {
                                question.options.forEach { option ->
                                    add(
                                        buildJsonObject {
                                            put("label", option.label)
                                            put("description", option.description)
                                        },
                                    )
                                }
                            }
                        },
                    )
                }
            }
        }
    }
}

private fun JsonObject.optionalBoolean(name: String): Boolean? {
    val el = this[name] ?: return null
    val prim = el as? JsonPrimitive ?: return null
    return prim.booleanOrNull
}

private fun WorkspaceState.toTranscriptSettingsJson(): JsonObject = buildJsonObject {
    put("showThinkingOnTimeline", agentTranscriptAutoExpandThinking)
    put("autoExpandToolSections", agentTranscriptAutoExpandTools)
    put("collapseActivityBetweenMessages", agentTranscriptCollapseActivityBlocks)
}
