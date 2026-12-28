package app.andy.desktop.service

import app.andy.desktop.service.remote.AndydMcpClient
import app.andy.desktop.service.remote.DesktopRemoteHostBridgeService
import app.andy.model.KnownHost
import app.andy.model.KnownHostSource
import app.andy.service.AgentRunService
import app.andy.service.RemoteHostBridgeService
import app.andy.service.RemoteHostExecResult
import app.andy.service.RemoteHostProject
import app.andy.service.RemoteHostProjectsResult
import app.andy.service.UnavailableAgentRunService
import app.andy.service.UnavailableProjectWorkflowService
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class McpHostToolsTest {
    private val json = Json { ignoreUnknownKeys = true }

    private val remoteHost = KnownHost(
        token = "100.119.214.51",
        displayName = "joeroskopf@100.119.214.51",
        sshTarget = "joeroskopf@100.119.214.51",
        user = "joeroskopf",
        os = "macOS",
        sources = listOf(KnownHostSource.SavedSsh, KnownHostSource.Tailscale),
    )

    @Test
    fun hostToolsResolveHostReferenceAndDelegateToInternalBridge(): Unit = runBlocking {
        val dir = Files.createTempDirectory("mcp-host-tools").toFile()
        val socketPath = File(dir, "andyd.sock")
        val fakeAgents = object : AgentRunService by UnavailableAgentRunService {
            override val knownHosts: StateFlow<List<KnownHost>> = MutableStateFlow(listOf(remoteHost))
            override suspend fun loadKnownHosts(forceRefresh: Boolean): List<KnownHost> = listOf(remoteHost)
        }
        var lastExec: Triple<KnownHost, String, String?>? = null
        var lastMcpCall: Triple<KnownHost, String, String>? = null
        val fakeBridge = object : RemoteHostBridgeService {
            override suspend fun exec(
                host: KnownHost,
                command: String,
                cwd: String?,
                timeoutSeconds: Int,
            ): Result<RemoteHostExecResult> {
                lastExec = Triple(host, command, cwd)
                return Result.success(RemoteHostExecResult(host, 0, "hello\n", ""))
            }

            override suspend fun mcpCall(
                host: KnownHost,
                tool: String,
                argumentsJson: String,
            ): Result<String> {
                lastMcpCall = Triple(host, tool, argumentsJson)
                return Result.success("""{"started":"task-remote-1"}""")
            }

            override suspend fun listProjects(host: KnownHost): Result<RemoteHostProjectsResult> =
                Result.success(
                    RemoteHostProjectsResult(
                        host = host,
                        projects = listOf(
                            RemoteHostProject("proj-andy", "Andy", "/Users/joeroskopf/Code/Andy/Andy", 4),
                        ),
                        andydRunning = true,
                    ),
                )
        }
        val unixServer = McpUnixSocketServer(socketPath) {
            Server(
                serverInfo = Implementation("andy-test", "1.0.0"),
                options = ServerOptions(
                    capabilities = ServerCapabilities(tools = ServerCapabilities.Tools(listChanged = true)),
                ),
            ).apply {
                registerAgentProjectTools(
                    agentRuns = fakeAgents,
                    projectWorkflows = UnavailableProjectWorkflowService,
                    remoteHostBridge = fakeBridge,
                )
            }
        }
        try {
            unixServer.startBlocking()
            val client = AndydMcpClient(socketPath)

            // 1. host.projects accepts `#token` directly
            val projectsRaw = client.callToolText(
                "host.projects",
                mapOf("host" to JsonPrimitive("#100.119.214.51")),
            )
            val projectsObj = json.parseToJsonElement(projectsRaw).jsonObject
            assertEquals("true", projectsObj["andydRunning"]?.jsonPrimitive?.content)
            val projects = projectsObj["projects"]!!.jsonArray
            assertEquals(1, projects.size)
            assertEquals("proj-andy", projects[0].jsonObject["id"]?.jsonPrimitive?.content)
            assertEquals(
                "/Users/joeroskopf/Code/Andy/Andy",
                projects[0].jsonObject["directory"]?.jsonPrimitive?.content,
            )

            // 2. host.mcp_call forwards tool + arguments to remote andyd
            val mcpRaw = client.callToolText(
                "host.mcp_call",
                mapOf(
                    "host" to JsonPrimitive("100.119.214.51"),
                    "tool" to JsonPrimitive("chat.start"),
                    "arguments" to buildJsonObject {
                        put("prompt", "build X")
                        put("projectId", "proj-andy")
                    },
                ),
            )
            assertTrue(mcpRaw.contains("task-remote-1"))
            assertEquals(remoteHost, lastMcpCall?.first)
            assertEquals("chat.start", lastMcpCall?.second)
            assertTrue(lastMcpCall!!.third.contains("build X"))

            // 3. host.exec runs command on resolved sshTarget
            val execRaw = client.callToolText(
                "host.exec",
                mapOf(
                    "host" to JsonPrimitive("#100.119.214.51"),
                    "command" to JsonPrimitive("echo hello"),
                    "cwd" to JsonPrimitive("/Users/joeroskopf/Code/Andy/Andy"),
                ),
            )
            val execObj = json.parseToJsonElement(execRaw).jsonObject
            assertEquals("0", execObj["exitCode"]?.jsonPrimitive?.content)
            assertEquals("hello\n", execObj["stdout"]?.jsonPrimitive?.content)
            assertEquals(remoteHost, lastExec?.first)
            assertEquals("/Users/joeroskopf/Code/Andy/Andy", lastExec?.third)

            // 4. Unknown host is rejected cleanly
            assertFailsWith<IllegalStateException> {
                client.callToolText(
                    "host.projects",
                    mapOf("host" to JsonPrimitive("#does-not-exist")),
                )
            }
        } finally {
            unixServer.stopBlocking()
            dir.deleteRecursively()
        }
    }

    @Test
    fun parsesComposerOptionsAndProjectListOutputs() {
        val bridge = DesktopRemoteHostBridgeService()
        val composer = """
            {
              "projects": [
                { "id": "", "label": "Inbox (no project)", "directory": "" },
                { "id": "proj-andy", "label": "Andy", "directory": "/Users/joeroskopf/Code/Andy/Andy" }
              ]
            }
        """.trimIndent()
        val parsed = bridge.parseComposerOptionsProjects(composer)
        assertEquals(1, parsed.size)
        assertEquals("proj-andy", parsed[0].id)
        assertEquals("Andy", parsed[0].name)
        assertEquals("/Users/joeroskopf/Code/Andy/Andy", parsed[0].directory)

        val counts = bridge.parseProjectListCounts("""[{"projectId":"proj-andy","taskCount":5}]""")
        assertEquals(mapOf("proj-andy" to 5), counts)
    }
}
