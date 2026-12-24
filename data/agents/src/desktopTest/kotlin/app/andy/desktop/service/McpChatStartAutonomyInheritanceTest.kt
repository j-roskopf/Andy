package app.andy.desktop.service

import app.andy.desktop.service.agents.mcpUrlWithCallerTaskId
import app.andy.model.AgentAutonomy
import app.andy.model.AgentKind
import app.andy.model.AgentSandboxMode
import app.andy.model.AgentSkill
import app.andy.model.AgentStatus
import app.andy.model.AgentTask
import app.andy.model.AgentTaskDraft
import app.andy.service.AgentRunService
import app.andy.service.UnavailableAgentRunService
import app.andy.service.UnavailableProjectWorkflowService
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.Channels
import java.nio.channels.SocketChannel
import java.util.Collections
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class McpChatStartAutonomyInheritanceTest {
    @Test
    fun mcpUrlWithCallerTaskIdAppendsQuery() {
        assertEquals(
            "http://127.0.0.1:8565/mcp-http?andyTaskId=task-1",
            mcpUrlWithCallerTaskId("http://127.0.0.1:8565/mcp-http", "task-1"),
        )
        assertEquals(
            "http://127.0.0.1:8565/mcp?foo=1&andyTaskId=task-1",
            mcpUrlWithCallerTaskId("http://127.0.0.1:8565/mcp?foo=1", "task-1"),
        )
        assertEquals(
            "http://127.0.0.1:8565/mcp-http",
            mcpUrlWithCallerTaskId("http://127.0.0.1:8565/mcp-http", "  "),
        )
    }

    @Test
    fun chatStartInheritsAutonomyFromCallerTaskIdWhenOmitted() = runBlocking {
        withHarness(parentAutonomy = AgentAutonomy.Full) { fake, socket ->
            val (isError, text) = callTool(
                socket,
                "chat.start",
                mapOf(
                    "prompt" to JsonPrimitive("keep going"),
                    "agent" to JsonPrimitive("Codex"),
                    "callerTaskId" to JsonPrimitive("parent-1"),
                ),
            )
            assertFalse(isError, text)
            assertEquals(AgentAutonomy.Full, fake.startCalls.single().draft.autonomy)
        }
    }

    @Test
    fun chatStartRequiresRuntimeAndModelForOllama() = runBlocking {
        withHarness(parentAutonomy = AgentAutonomy.Standard) { fake, socket ->
            val (missingRuntime, runtimeText) = callTool(
                socket,
                "chat.start",
                mapOf(
                    "prompt" to JsonPrimitive("use local llama"),
                    "agent" to JsonPrimitive("Ollama"),
                    "model" to JsonPrimitive("llama3.2"),
                ),
            )
            assertTrue(missingRuntime, runtimeText)
            assertTrue("runtime is required" in runtimeText, runtimeText)
            assertTrue(fake.startCalls.isEmpty())

            val (missingModel, modelText) = callTool(
                socket,
                "chat.start",
                mapOf(
                    "prompt" to JsonPrimitive("use local llama"),
                    "agent" to JsonPrimitive("Ollama"),
                    "runtime" to JsonPrimitive("Goose"),
                ),
            )
            assertTrue(missingModel, modelText)
            assertTrue("model is required" in modelText, modelText)
            assertTrue(fake.startCalls.isEmpty())

            val (ok, text) = callTool(
                socket,
                "chat.start",
                mapOf(
                    "prompt" to JsonPrimitive("use local llama"),
                    "agent" to JsonPrimitive("Ollama"),
                    "runtime" to JsonPrimitive("Goose"),
                    "model" to JsonPrimitive("llama3.2"),
                ),
            )
            assertFalse(ok, text)
            val draft = fake.startCalls.single().draft
            assertEquals(AgentKind.Ollama, draft.agent)
            assertEquals(app.andy.model.LocalAgentRuntime.Goose, draft.localRuntime)
            assertEquals("ollama/llama3.2", draft.model)
        }
    }

    @Test
    fun chatStartInheritsAutonomyFromSessionCallerTaskIdWhenOmitted() = runBlocking {
        withHarness(
            parentAutonomy = AgentAutonomy.Full,
            sessionCallerTaskId = "parent-1",
        ) { fake, socket ->
            val (isError, text) = callTool(
                socket,
                "chat.start",
                mapOf(
                    "prompt" to JsonPrimitive("keep going"),
                    "agent" to JsonPrimitive("Codex"),
                ),
            )
            assertFalse(isError, text)
            assertEquals(AgentAutonomy.Full, fake.startCalls.single().draft.autonomy)
        }
    }

    @Test
    fun chatStartExplicitAutonomyWinsOverCaller() = runBlocking {
        withHarness(parentAutonomy = AgentAutonomy.Full) { fake, socket ->
            val (isError, text) = callTool(
                socket,
                "chat.start",
                mapOf(
                    "prompt" to JsonPrimitive("verify only"),
                    "agent" to JsonPrimitive("Codex"),
                    "callerTaskId" to JsonPrimitive("parent-1"),
                    "autonomy" to JsonPrimitive("ReadOnly"),
                ),
            )
            assertFalse(isError, text)
            assertEquals(AgentAutonomy.ReadOnly, fake.startCalls.single().draft.autonomy)
        }
    }

    @Test
    fun chatStartInheritsProjectAndDirectoryFromCallerWhenOmitted() = runBlocking {
        withHarness(parentAutonomy = AgentAutonomy.Full) { fake, socket ->
            fake.seedParent(
                id = "parent-1",
                autonomy = AgentAutonomy.Full,
                projectId = "andy-project",
                cwd = "/tmp/andy-project/.andy-worktrees/parent",
                originDir = "/tmp/andy-project",
            )
            val (isError, text) = callTool(
                socket,
                "chat.start",
                mapOf(
                    "prompt" to JsonPrimitive("continue in context"),
                    "agent" to JsonPrimitive("Codex"),
                    "callerTaskId" to JsonPrimitive("parent-1"),
                ),
            )
            assertFalse(isError, text)
            assertEquals("andy-project", fake.startCalls.single().draft.projectId)
            assertEquals("/tmp/andy-project/.andy-worktrees/parent", fake.startCalls.single().draft.directory)
        }
    }

    @Test
    fun worktreeChildInheritsRepositoryRootForCreation() = runBlocking {
        withHarness(parentAutonomy = AgentAutonomy.Full) { fake, socket ->
            fake.seedParent(
                id = "parent-1",
                autonomy = AgentAutonomy.Full,
                projectId = "andy-project",
                cwd = "/tmp/andy-project/.andy-worktrees/parent",
                originDir = "/tmp/andy-project",
            )
            val (isError, text) = callTool(
                socket,
                "chat.start",
                mapOf(
                    "prompt" to JsonPrimitive("continue in a child worktree"),
                    "agent" to JsonPrimitive("Codex"),
                    "callerTaskId" to JsonPrimitive("parent-1"),
                    "useWorktree" to JsonPrimitive(true),
                ),
            )
            assertFalse(isError, text)
            assertEquals("/tmp/andy-project", fake.startCalls.single().draft.directory)
        }
    }

    @Test
    fun chatStartInheritsSandboxAndParentChatFromCallerWhenOmitted() = runBlocking {
        withHarness(parentAutonomy = AgentAutonomy.Full) { fake, socket ->
            val (isError, text) = callTool(
                socket,
                "chat.start",
                mapOf(
                    "prompt" to JsonPrimitive("advise only"),
                    "agent" to JsonPrimitive("Codex"),
                    "callerTaskId" to JsonPrimitive("parent-1"),
                    "autonomy" to JsonPrimitive("ReadOnly"),
                ),
            )
            assertFalse(isError, text)
            val draft = fake.startCalls.single().draft
            assertEquals(AgentAutonomy.ReadOnly, draft.autonomy)
            // Explicit ReadOnly keeps the parent's sandbox (None for Full) so advisors
            // retain network approvals; edit tools stay gated by autonomy.
            assertEquals(AgentSandboxMode.None, draft.sandboxMode)
            assertEquals("parent-1", draft.parentChatTaskId)
        }
    }

    @Test
    fun chatStartDerivesAutonomyFromParentSandboxWhenBothOmitted() = runBlocking {
        withHarness(parentAutonomy = AgentAutonomy.ReadOnly) { fake, socket ->
            fake.seedParent(
                id = "parent-1",
                autonomy = AgentAutonomy.ReadOnly,
                sandboxMode = AgentSandboxMode.None,
            )
            val (isError, text) = callTool(
                socket,
                "chat.start",
                mapOf(
                    "prompt" to JsonPrimitive("implement it"),
                    "agent" to JsonPrimitive("Cursor"),
                    "callerTaskId" to JsonPrimitive("parent-1"),
                ),
            )
            assertFalse(isError, text)
            val draft = fake.startCalls.single().draft
            assertEquals(AgentAutonomy.Full, draft.autonomy)
            assertEquals(AgentSandboxMode.None, draft.sandboxMode)
        }
    }

    @Test
    fun chatStartExplicitSandboxWinsOverCaller() = runBlocking {
        withHarness(parentAutonomy = AgentAutonomy.Full) { fake, socket ->
            val (isError, text) = callTool(
                socket,
                "chat.start",
                mapOf(
                    "prompt" to JsonPrimitive("tight sandbox"),
                    "agent" to JsonPrimitive("Codex"),
                    "callerTaskId" to JsonPrimitive("parent-1"),
                    "autonomy" to JsonPrimitive("ReadOnly"),
                    "sandboxMode" to JsonPrimitive("ReadOnly"),
                ),
            )
            assertFalse(isError, text)
            val draft = fake.startCalls.single().draft
            assertEquals(AgentSandboxMode.ReadOnly, draft.sandboxMode)
            assertEquals("parent-1", draft.parentChatTaskId)
        }
    }

    @Test
    fun chatStartExplicitParentChatWinsOverCaller() = runBlocking {
        withHarness(parentAutonomy = AgentAutonomy.Full) { fake, socket ->
            val (isError, text) = callTool(
                socket,
                "chat.start",
                mapOf(
                    "prompt" to JsonPrimitive("side chat"),
                    "agent" to JsonPrimitive("Codex"),
                    "callerTaskId" to JsonPrimitive("parent-1"),
                    "parentChatTaskId" to JsonPrimitive("other-parent"),
                ),
            )
            assertFalse(isError, text)
            assertEquals("other-parent", fake.startCalls.single().draft.parentChatTaskId)
        }
    }

    @Test
    fun chatStartDefaultsToStandardWithoutCaller() = runBlocking {
        withHarness(parentAutonomy = AgentAutonomy.Full, seedParent = false) { fake, socket ->
            val (isError, text) = callTool(
                socket,
                "chat.start",
                mapOf(
                    "prompt" to JsonPrimitive("solo"),
                    "agent" to JsonPrimitive("Codex"),
                ),
            )
            assertFalse(isError, text)
            assertEquals(AgentAutonomy.Standard, fake.startCalls.single().draft.autonomy)
        }
    }

    private suspend fun withHarness(
        parentAutonomy: AgentAutonomy,
        sessionCallerTaskId: String? = null,
        seedParent: Boolean = true,
        block: suspend (FakeAutonomyAgentRunService, File) -> Unit,
    ) {
        val dir = File.createTempFile("andy-mcp-autonomy", null).also {
            it.delete()
            it.mkdirs()
        }
        val socketPath = File(dir, "andyd.sock")
        val fake = FakeAutonomyAgentRunService()
        if (seedParent) {
            fake.seedParent("parent-1", parentAutonomy)
        }
        val unixServer = McpUnixSocketServer(socketPath) {
            Server(
                serverInfo = Implementation("andy-test", "1.0.0"),
                options = ServerOptions(capabilities = ServerCapabilities(tools = ServerCapabilities.Tools(listChanged = true))),
            ).apply {
                registerAgentProjectTools(
                    fake,
                    UnavailableProjectWorkflowService,
                    callerTaskId = sessionCallerTaskId,
                )
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            unixServer.startBlocking()
            withTimeout(10_000) { while (!socketPath.exists()) delay(25) }
            block(fake, socketPath)
        } finally {
            unixServer.stopBlocking()
            scope.cancel()
            dir.deleteRecursively()
        }
    }
}

private suspend fun callTool(
    socketPath: File,
    name: String,
    arguments: Map<String, kotlinx.serialization.json.JsonElement>,
): Pair<Boolean, String> = withContext(Dispatchers.IO) {
    val json = Json { ignoreUnknownKeys = true }
    SocketChannel.open(StandardProtocolFamily.UNIX).use { channel ->
        channel.connect(UnixDomainSocketAddress.of(socketPath.toPath()))
        val reader = BufferedReader(Channels.newReader(channel, Charsets.UTF_8))
        val writer = BufferedWriter(Channels.newWriter(channel, Charsets.UTF_8))

        writer.write(
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", 1)
                put("method", "initialize")
                put(
                    "params",
                    buildJsonObject {
                        put("protocolVersion", "2024-11-05")
                        put("capabilities", buildJsonObject {})
                        put(
                            "clientInfo",
                            buildJsonObject {
                                put("name", "andy-test")
                                put("version", "1.0.0")
                            },
                        )
                    },
                )
            }.toString(),
        )
        writer.write("\n")
        writer.flush()
        readJsonRpcResponse(reader, json, expectedId = 1, label = "initialize")

        writer.write(buildJsonObject { put("jsonrpc", "2.0"); put("method", "notifications/initialized") }.toString())
        writer.write("\n")
        writer.flush()

        writer.write(
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", 2)
                put("method", "tools/call")
                put(
                    "params",
                    buildJsonObject {
                        put("name", name)
                        put("arguments", kotlinx.serialization.json.JsonObject(arguments))
                    },
                )
            }.toString(),
        )
        writer.write("\n")
        writer.flush()

        val root = readJsonRpcResponse(reader, json, expectedId = 2, label = name)
        val rpcError = root["error"]?.jsonObject
        if (rpcError != null) {
            return@use true to (rpcError["message"]?.jsonPrimitive?.contentOrNull ?: rpcError.toString())
        }
        val result = root["result"]?.jsonObject ?: error("missing result for $name: $root")
        val content = result["content"]?.jsonArray
        val text = content?.firstOrNull()?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull.orEmpty()
        val isError = result["isError"]?.jsonPrimitive?.booleanOrNull == true
        isError to text
    }
}

private fun readJsonRpcResponse(
    reader: BufferedReader,
    json: Json,
    expectedId: Int,
    label: String,
): kotlinx.serialization.json.JsonObject {
    while (true) {
        val line = reader.readLine() ?: error("no response for $label (id=$expectedId)")
        if (line.isBlank()) continue
        val root = json.parseToJsonElement(line).jsonObject
        if (root["id"]?.jsonPrimitive?.intOrNull == expectedId) {
            return root
        }
    }
}

private class FakeAutonomyAgentRunService : AgentRunService by UnavailableAgentRunService {
    data class StartCall(val draft: AgentTaskDraft)

    private val _tasks = MutableStateFlow<List<AgentTask>>(emptyList())
    override val tasks: StateFlow<List<AgentTask>> = _tasks
    val startCalls: MutableList<StartCall> = Collections.synchronizedList(mutableListOf())

    fun seedParent(
        id: String,
        autonomy: AgentAutonomy,
        projectId: String? = null,
        cwd: String? = null,
        originDir: String? = null,
        sandboxMode: AgentSandboxMode? = null,
    ) {
        _tasks.value = _tasks.value.filterNot { it.id == id } + AgentTask(
            id = id,
            title = "parent",
            prompt = "loop",
            agent = AgentKind.Codex,
            status = AgentStatus.Working,
            createdAtMillis = 1,
            autonomy = autonomy,
            sandboxMode = sandboxMode,
            projectId = projectId,
            cwd = cwd,
            originDir = originDir,
            attachAndyMcp = true,
        )
    }

    override suspend fun createAndStart(draft: AgentTaskDraft): AgentTask {
        startCalls += StartCall(draft)
        val task = AgentTask(
            id = "child-${startCalls.size}",
            title = draft.title,
            prompt = draft.prompt,
            agent = draft.agent,
            status = AgentStatus.Working,
            createdAtMillis = 1,
            autonomy = draft.autonomy,
            sandboxMode = draft.sandboxMode,
            parentChatTaskId = draft.parentChatTaskId,
            attachAndyMcp = draft.attachAndyMcp,
        )
        _tasks.value = _tasks.value + task
        return task
    }

    @Suppress("UNUSED_PARAMETER")
    override fun resume(
        taskId: String,
        followUp: String,
        imagePaths: List<String>,
        skills: List<AgentSkill>,
        contextBundleIds: List<String>,
        provenance: app.andy.model.AgentContextualProvenance?,
        attachments: List<app.andy.model.AgentAttachment>,
    ) = Unit
}
