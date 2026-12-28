package app.andy.desktop.service.webchat

import app.andy.desktop.service.DesktopMcpServerService
import app.andy.desktop.service.DesktopWorkspaceStore
import app.andy.model.ActionProject
import app.andy.model.ActionsConfig
import app.andy.model.AgentKind
import app.andy.model.AgentLaneKind
import app.andy.model.AgentModelOption
import app.andy.model.AgentProviderDefaults
import app.andy.model.AgentReasoningEffort
import app.andy.model.AgentSkill
import app.andy.model.AgentSlashCommand
import app.andy.model.AgentStatus
import app.andy.model.AgentTask
import app.andy.model.AgentTaskDraft
import app.andy.model.KnownHost
import app.andy.model.KnownHostSource
import app.andy.model.AgentUserInputOption
import app.andy.model.AgentUserInputOrigin
import app.andy.model.AgentUserInputQuestion
import app.andy.model.AgentUserInputRequest
import app.andy.model.LocalAgentRuntime
import app.andy.model.MdnsService
import app.andy.model.SdkDiscovery
import app.andy.model.WorkspaceState
import app.andy.service.ActionConfigStore
import app.andy.service.AgentRunService
import app.andy.service.CommandResult
import app.andy.service.DeviceService
import app.andy.service.MirrorEngine
import app.andy.service.MirrorFrame
import app.andy.service.MirrorInput
import app.andy.service.MirrorSession
import app.andy.service.MirrorVideoConfig
import app.andy.service.UnavailableAccessibilityService
import app.andy.service.UnavailableAgentRunService
import app.andy.service.UnavailableAppService
import app.andy.service.UnavailableAvdService
import app.andy.service.UnavailableBugService
import app.andy.service.UnavailableCrashInspectorService
import app.andy.service.UnavailableEmulatorControls
import app.andy.service.UnavailableFileService
import app.andy.service.UnavailableHeapDumpService
import app.andy.service.UnavailableIntentService
import app.andy.service.UnavailableLogcatService
import app.andy.service.UnavailableMetricsService
import app.andy.service.UnavailableProjectWorkflowService
import app.andy.service.UnavailableProxyService
import app.andy.service.UnavailableRecordingExportService
import app.andy.service.UnavailableViewHierarchyService
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.patch
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

class WebChatHttpServerTest {
    private lateinit var workspaceFile: File
    private lateinit var workspaceStore: DesktopWorkspaceStore
    private lateinit var agents: FakeAgentRuns
    private lateinit var mcp: DesktopMcpServerService
    private var port: Int = 0
    private val token = "test-network-token-abcdefghijklmnopqrstuvwxyz"

    @BeforeTest
    fun setUp() {
        runBlocking {
            workspaceFile = File.createTempFile("andy-webchat-ws", ".properties")
            workspaceStore = DesktopWorkspaceStore(workspaceFile)
            workspaceStore.save(
                WorkspaceState(
                    mcpServerEnabled = true,
                    mcpServerPort = 0,
                    networkAccessEnabled = false,
                    networkAccessToken = token,
                ),
            )
            agents = FakeAgentRuns()
            mcp = DesktopMcpServerService(
                devices = StubDevices,
                emulatorControls = UnavailableEmulatorControls,
                avd = UnavailableAvdService,
                mirror = StubMirror,
                logcat = UnavailableLogcatService,
                intents = UnavailableIntentService,
                apps = UnavailableAppService,
                files = UnavailableFileService,
                proxy = UnavailableProxyService,
                accessibility = UnavailableAccessibilityService,
                viewHierarchy = UnavailableViewHierarchyService,
                workspaceStore = workspaceStore,
                metrics = UnavailableMetricsService,
                crashInspector = UnavailableCrashInspectorService,
                heapDump = UnavailableHeapDumpService,
                bugs = UnavailableBugService,
                recordingExport = UnavailableRecordingExportService,
                webPush = WebPushService(workspaceStore, PushSubscriptionStore(File.createTempFile("push", ".json"))),
                actionConfig = FakeActionConfig,
            )
            mcp.stopGracePeriodMillis = 0L
            mcp.stopTimeoutMillis = 250L
            mcp.bindAgentServices(agents, UnavailableProjectWorkflowService)
            port = ephemeralPort()
            var result = mcp.startHttpBlocking(port)
            var attempt = 1
            while (!result.isSuccess && attempt < 5) {
                port = ephemeralPort()
                result = mcp.startHttpBlocking(port)
                attempt++
            }
            assertTrue(result.isSuccess, result.stderr)
        }
    }

    @AfterTest
    fun tearDown() {
        runBlocking {
            if (::mcp.isInitialized) mcp.stop()
            if (::workspaceFile.isInitialized) workspaceFile.delete()
        }
    }

    @Test
    fun transcriptSettingsGetAndPatch() = runBlocking {
        val client = HttpClient(CIO)
        try {
            val get = client.get("http://127.0.0.1:$port/api/settings/transcript") {
                header(HttpHeaders.Authorization, "Bearer $token")
            }
            assertEquals(HttpStatusCode.OK, get.status)
            assertTrue(get.bodyAsText().contains("\"showThinkingOnTimeline\":false"), get.bodyAsText())
            assertTrue(get.bodyAsText().contains("\"autoExpandToolSections\":false"), get.bodyAsText())
            assertTrue(get.bodyAsText().contains("\"collapseActivityBetweenMessages\":false"), get.bodyAsText())

            val patch = client.patch("http://127.0.0.1:$port/api/settings/transcript") {
                header(HttpHeaders.Authorization, "Bearer $token")
                contentType(ContentType.Application.Json)
                setBody(
                    """{"showThinkingOnTimeline":true,"autoExpandToolSections":true,"collapseActivityBetweenMessages":true}""",
                )
            }
            assertEquals(HttpStatusCode.OK, patch.status, patch.bodyAsText())
            assertTrue(patch.bodyAsText().contains("\"showThinkingOnTimeline\":true"), patch.bodyAsText())

            val loaded = workspaceStore.load()
            assertEquals(true, loaded.agentTranscriptAutoExpandThinking)
            assertEquals(true, loaded.agentTranscriptAutoExpandTools)
            assertEquals(true, loaded.agentTranscriptCollapseActivityBlocks)

            val partial = client.patch("http://127.0.0.1:$port/api/settings/transcript") {
                header(HttpHeaders.Authorization, "Bearer $token")
                contentType(ContentType.Application.Json)
                setBody("""{"autoExpandToolSections":false}""")
            }
            assertEquals(HttpStatusCode.OK, partial.status, partial.bodyAsText())
            val afterPartial = workspaceStore.load()
            assertEquals(true, afterPartial.agentTranscriptAutoExpandThinking)
            assertEquals(false, afterPartial.agentTranscriptAutoExpandTools)
            assertEquals(true, afterPartial.agentTranscriptCollapseActivityBlocks)
        } finally {
            client.close()
        }
    }

    @Test
    fun unknownApiPathReturnsJsonNotHtml() = runBlocking {
        val client = HttpClient(CIO)
        try {
            val response = client.get("http://127.0.0.1:$port/api/settings/does-not-exist") {
                header(HttpHeaders.Authorization, "Bearer $token")
            }
            assertEquals(HttpStatusCode.NotFound, response.status)
            val body = response.bodyAsText()
            assertTrue(body.contains("\"error\""), body)
            assertTrue(!body.contains("<!DOCTYPE", ignoreCase = true), body)
        } finally {
            client.close()
        }
    }

    @Test
    fun providerLoginOpensHostTerminalAndChatJsonIncludesRecovery() = runBlocking {
        agents.setError(
            "acp-1",
            AgentStatus.Error,
            "Not logged in — press Sign in (or run `codex login` on the host), then retry",
        )
        val client = HttpClient(CIO)
        try {
            val detail = client.get("http://127.0.0.1:$port/api/chats/acp-1") {
                header(HttpHeaders.Authorization, "Bearer $token")
            }
            assertEquals(HttpStatusCode.OK, detail.status)
            val detailBody = detail.bodyAsText()
            assertTrue(detailBody.contains("\"providerAuthRecovery\""), detailBody)
            assertTrue(detailBody.contains("\"command\":\"codex login\""), detailBody)

            val login = client.post("http://127.0.0.1:$port/api/chats/acp-1/provider-login") {
                header(HttpHeaders.Authorization, "Bearer $token")
                contentType(ContentType.Application.Json)
                setBody("{}")
            }
            assertEquals(HttpStatusCode.OK, login.status, login.bodyAsText())
            val loginBody = login.bodyAsText()
            assertTrue(loginBody.contains("\"opened\":true"), loginBody)
            assertTrue(loginBody.contains("\"command\":\"codex login\""), loginBody)
            assertTrue(loginBody.contains("Switch to that computer") || loginBody.contains("Mac"), loginBody)
            assertEquals(AgentKind.Codex, agents.lastProviderLogin)

            val byAgent = client.post("http://127.0.0.1:$port/api/providers/ClaudeCode/login") {
                header(HttpHeaders.Authorization, "Bearer $token")
                contentType(ContentType.Application.Json)
                setBody("{}")
            }
            assertEquals(HttpStatusCode.OK, byAgent.status, byAgent.bodyAsText())
            assertTrue(byAgent.bodyAsText().contains("\"command\":\"claude\""), byAgent.bodyAsText())
            assertEquals(AgentKind.ClaudeCode, agents.lastProviderLogin)
        } finally {
            client.close()
        }
    }

    @Test
    fun loopbackWithoutTokenSucceeds() = runBlocking {
        val client = HttpClient(CIO)
        try {
            val response = client.get("http://127.0.0.1:$port/api/chats")
            assertEquals(HttpStatusCode.OK, response.status)
            val body = response.bodyAsText()
            assertTrue(body.contains("acp-1"))
            assertTrue(!body.contains("term-1"), "terminal-lane chats must be filtered out")
        } finally {
            client.close()
        }
    }

    @Test
    fun archivedChatsAreHiddenByDefaultAndIncludedOnRequest() = runBlocking {
        agents.setArchived("acp-1", true)
        val client = HttpClient(CIO)
        try {
            val hidden = client.get("http://127.0.0.1:$port/api/chats")
            assertEquals(HttpStatusCode.OK, hidden.status)
            assertTrue(!hidden.bodyAsText().contains("acp-1"), "archived chats must be hidden by default")

            val included = client.get("http://127.0.0.1:$port/api/chats?includeArchived=true")
            assertEquals(HttpStatusCode.OK, included.status)
            assertTrue(included.bodyAsText().contains("acp-1"), "includeArchived must surface archived chats")
        } finally {
            agents.setArchived("acp-1", false)
            client.close()
        }
    }

    @Test
    fun terminalChatWithPendingDecisionIsVisibleAndRespondable() = runBlocking {
        agents.setUserInput(
            "term-1",
            AgentUserInputRequest(
                id = "q-term",
                origin = AgentUserInputOrigin.Artifact,
                questions = listOf(
                    AgentUserInputQuestion(
                        id = "platform_scope",
                        question = "Which platforms?",
                        options = listOf(
                            AgentUserInputOption("Desktop only"),
                            AgentUserInputOption("Desktop and web"),
                        ),
                    ),
                ),
            ),
        )
        val client = HttpClient(CIO)
        try {
            val list = client.get("http://127.0.0.1:$port/api/chats")
            assertEquals(HttpStatusCode.OK, list.status)
            assertTrue(list.bodyAsText().contains("term-1"), "blocked terminal decision should list")

            val detail = client.get("http://127.0.0.1:$port/api/chats/term-1")
            assertEquals(HttpStatusCode.OK, detail.status)
            assertTrue(detail.bodyAsText().contains("platform_scope"))

            val respond = client.post("http://127.0.0.1:$port/api/chats/term-1/respond") {
                contentType(ContentType.Application.Json)
                setBody("""{"requestId":"q-term","answers":{"platform_scope":"Desktop only"}}""")
            }
            assertEquals(HttpStatusCode.OK, respond.status)
        } finally {
            client.close()
            agents.setUserInput("term-1", null)
        }
    }

    @Test
    fun chatJsonIncludesPlanModeAndImplementPlanEndpoint() = runBlocking {
        agents.setPlanMode("acp-1", true)
        val client = HttpClient(CIO)
        try {
            val detail = client.get("http://127.0.0.1:$port/api/chats/acp-1") {
                header(HttpHeaders.Authorization, "Bearer $token")
            }
            assertEquals(HttpStatusCode.OK, detail.status)
            val body = detail.bodyAsText()
            assertTrue(body.contains("\"planMode\":true"), body)
            assertTrue(body.contains("\"status\":\"Done\""), body)

            val implement = client.post("http://127.0.0.1:$port/api/chats/acp-1/implement-plan") {
                header(HttpHeaders.Authorization, "Bearer $token")
                contentType(ContentType.Application.Json)
                setBody("{}")
            }
            assertEquals(HttpStatusCode.OK, implement.status, implement.bodyAsText())
            assertEquals("acp-1" to "Implement the plan.", agents.lastResume)
            assertTrue(
                agents.tasks.value.first { it.id == "acp-1" }.planMode.not(),
                "implement should clear plan mode",
            )
        } finally {
            client.close()
        }
    }

    @Test
    fun authPluginRejectsMissingTokenForNonLoopback() {
        val limiter = AuthFailureLimiter(10, 60_000, 60_000) { 0L }
        assertEquals(
            HttpStatusCode.Unauthorized,
            evaluateNetworkAccessAuth("203.0.113.10", null, token, limiter),
        )
        assertEquals(
            HttpStatusCode.Unauthorized,
            evaluateNetworkAccessAuth("203.0.113.10", "wrong", token, limiter),
        )
        assertEquals(
            null,
            evaluateNetworkAccessAuth("203.0.113.10", token, token, limiter),
        )
    }

    @Test
    fun modelsListsProviderDefaultAndCatalogOptions() = runBlocking {
        agents.setProviderModels(
            AgentKind.Codex to listOf(
                AgentModelOption("gpt-5.6-sol", "GPT-5.6 Sol", listOf(AgentReasoningEffort.High)),
            ),
        )
        agents.setProviderDefaults(
            AgentKind.Codex to AgentProviderDefaults(model = "gpt-5.6-sol"),
        )
        val client = HttpClient(CIO)
        try {
            val response = client.get("http://127.0.0.1:$port/api/models?agent=Codex")
            assertEquals(HttpStatusCode.OK, response.status)
            val body = response.bodyAsText()
            assertTrue(body.contains("Provider default"))
            assertTrue(body.contains("gpt-5.6-sol"))
            assertTrue(body.contains("\"defaultModel\":\"gpt-5.6-sol\""))
        } finally {
            client.close()
        }
    }

    @Test
    fun startRejectsNonAcpAgent() = runBlocking {
        val client = HttpClient(CIO)
        try {
            val response = client.post("http://127.0.0.1:$port/api/chats/start") {
                contentType(ContentType.Application.Json)
                setBody(
                    """{"prompt":"hi","agent":"Hermes","directory":"/tmp","autonomy":"Standard"}""",
                )
            }
            assertEquals(HttpStatusCode.BadRequest, response.status)
            assertTrue(response.bodyAsText().contains("ACP-lane"))
        } finally {
            client.close()
        }
    }

    @Test
    fun replyRejectsNonStringMessageWithBadRequest() = runBlocking {
        val client = HttpClient(CIO)
        try {
            val response = client.post("http://127.0.0.1:$port/api/chats/acp-1/reply") {
                contentType(ContentType.Application.Json)
                setBody("""{"message":{"nested":true}}""")
            }
            assertEquals(HttpStatusCode.BadRequest, response.status)
            assertTrue(response.bodyAsText().contains("message must be string"))
        } finally {
            client.close()
        }
    }

    @Test
    fun respondRejectsNonStringAnswerValuesWithBadRequest() = runBlocking {
        val client = HttpClient(CIO)
        try {
            val response = client.post("http://127.0.0.1:$port/api/chats/acp-1/respond") {
                contentType(ContentType.Application.Json)
                setBody("""{"requestId":"r1","answers":{"q1":["not","a","string"]}}""")
            }
            assertEquals(HttpStatusCode.BadRequest, response.status)
            assertTrue(response.bodyAsText().contains("answers values must be strings"))
        } finally {
            client.close()
        }
    }

    @Test
    fun startRejectsNonStringPromptWithBadRequest() = runBlocking {
        val client = HttpClient(CIO)
        try {
            val response = client.post("http://127.0.0.1:$port/api/chats/start") {
                contentType(ContentType.Application.Json)
                setBody("""{"prompt":123,"agent":"Codex"}""")
            }
            assertEquals(HttpStatusCode.BadRequest, response.status)
            assertTrue(response.bodyAsText().contains("prompt must be string"))
        } finally {
            client.close()
        }
    }

    @Test
    fun subscribeEscapesErrorPayloadAsJson() = runBlocking {
        val client = HttpClient(CIO)
        try {
            val response = client.post("http://127.0.0.1:$port/api/push/subscribe") {
                contentType(ContentType.Application.Json)
                // Missing keys → WebPushService throws; message must not break JSON.
                setBody("""{"endpoint":"https://example.com/push"}""")
            }
            assertEquals(HttpStatusCode.BadRequest, response.status)
            val body = response.bodyAsText()
            // Valid JSON object with an "error" string (no raw quote injection).
            assertTrue(body.startsWith("{") && body.endsWith("}"))
            assertTrue(body.contains("\"error\""))
        } finally {
            client.close()
        }
    }

    @Test
    fun loopbackPushSubscribeWithoutNetworkAccess() = runBlocking {
        val client = HttpClient(CIO)
        try {
            val response = client.post("http://127.0.0.1:$port/api/push/subscribe") {
                contentType(ContentType.Application.Json)
                setBody(
                    """{"endpoint":"https://push.example.test/ep","keys":{"p256dh":"key","auth":"auth"}}""",
                )
            }
            assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())
            assertTrue(response.bodyAsText().contains("ok"))
        } finally {
            client.close()
        }
    }

    @Test
    fun websocketAcceptsTokenQueryParam() = runBlocking {
        val client = HttpClient(CIO) { install(WebSockets) }
        try {
            client.webSocket("ws://127.0.0.1:$port/ws/chats/acp-1?token=$token") {
                val frame = incoming.receive() as Frame.Text
                val text = frame.readText()
                assertTrue(text.contains("\"taskId\":\"acp-1\""))
                // Initial snapshot must carry replaceFrom=0 so REST-preloaded clients
                // replace history instead of appending a duplicate transcript.
                assertTrue(text.contains("\"replaceFrom\":0"), text)
            }
        } finally {
            client.close()
        }
    }

    @Test
    fun staticIndexServed() = runBlocking {
        val client = HttpClient(CIO)
        try {
            val response = client.get("http://127.0.0.1:$port/")
            assertEquals(HttpStatusCode.OK, response.status)
            assertTrue(response.bodyAsText().contains("Andy"))
        } finally {
            client.close()
        }
    }

    @Test
    fun staticAssetsAllowedWithoutTokenForNonLoopback() = runBlocking {
        mcp.authPeerAddressOverride = "203.0.113.50"
        val client = HttpClient(CIO)
        try {
            val index = client.get("http://127.0.0.1:$port/?token=$token")
            assertEquals(HttpStatusCode.OK, index.status)
            assertTrue(index.bodyAsText().contains("Andy"))

            val js = client.get("http://127.0.0.1:$port/app.js")
            assertEquals(HttpStatusCode.OK, js.status)

            val css = client.get("http://127.0.0.1:$port/styles.css")
            assertEquals(HttpStatusCode.OK, css.status)

            val manifest = client.get("http://127.0.0.1:$port/manifest.json")
            assertEquals(HttpStatusCode.OK, manifest.status)

            val api = client.get("http://127.0.0.1:$port/api/chats")
            assertEquals(HttpStatusCode.Unauthorized, api.status)
        } finally {
            mcp.authPeerAddressOverride = null
            client.close()
        }
    }

    @Test
    fun websocketRejectsNonLoopbackWithoutTokenWith4401() = runBlocking {
        mcp.authPeerAddressOverride = "203.0.113.50"
        val client = HttpClient(CIO) { install(WebSockets) }
        try {
            val session = client.webSocketSession("ws://127.0.0.1:$port/ws/chats/acp-1")
            val reason = withTimeout(5_000) { session.closeReason.await() }
            assertEquals(
                NetworkAccessAuthFailureCloseCode.toShort(),
                reason?.code,
                "expected auth close code, got $reason",
            )
        } finally {
            mcp.authPeerAddressOverride = null
            client.close()
        }
    }

    @Test
    fun websocketRejectsNonLoopbackWithWrongTokenWith4401() = runBlocking {
        mcp.authPeerAddressOverride = "203.0.113.50"
        val client = HttpClient(CIO) { install(WebSockets) }
        try {
            val session = client.webSocketSession("ws://127.0.0.1:$port/ws/chats/acp-1?token=wrong")
            val reason = withTimeout(5_000) { session.closeReason.await() }
            assertEquals(NetworkAccessAuthFailureCloseCode.toShort(), reason?.code)
        } finally {
            mcp.authPeerAddressOverride = null
            client.close()
        }
    }

    @Test
    fun websocketAcceptsNonLoopbackWithTokenQuery() = runBlocking {
        mcp.authPeerAddressOverride = "203.0.113.50"
        val client = HttpClient(CIO) { install(WebSockets) }
        try {
            client.webSocket("ws://127.0.0.1:$port/ws/chats/acp-1?token=$token") {
                val frame = incoming.receive() as Frame.Text
                assertTrue(frame.readText().contains("\"taskId\":\"acp-1\""))
            }
        } finally {
            mcp.authPeerAddressOverride = null
            client.close()
        }
    }

    @Test
    fun bearerTokenWorksOnLoopbackToo() = runBlocking {
        val client = HttpClient(CIO)
        try {
            val response = client.get("http://127.0.0.1:$port/api/chats") {
                header(HttpHeaders.Authorization, "Bearer $token")
            }
            assertEquals(HttpStatusCode.OK, response.status)
        } finally {
            client.close()
        }
    }

    @Test
    fun networkAccessOnRequiresTokenEvenOnLoopback() = runBlocking {
        workspaceStore.save(workspaceStore.load().copy(networkAccessEnabled = true))
        // Restart so the auth plugin sees enabled=true from workspace on each call
        // (providers re-read workspace; no rebind required for this flag).
        val client = HttpClient(CIO)
        try {
            val denied = client.get("http://127.0.0.1:$port/api/chats")
            assertEquals(HttpStatusCode.Unauthorized, denied.status)

            val ok = client.get("http://127.0.0.1:$port/api/chats") {
                header(HttpHeaders.Authorization, "Bearer $token")
            }
            assertEquals(HttpStatusCode.OK, ok.status)
        } finally {
            workspaceStore.save(workspaceStore.load().copy(networkAccessEnabled = false))
            client.close()
        }
    }

    @Test
    fun tailscaleOnlyRejectsLanPeerEvenWithToken() = runBlocking {
        workspaceStore.save(
            workspaceStore.load().copy(
                networkAccessEnabled = true,
                networkAccessTailscaleOnly = true,
            ),
        )
        mcp.authPeerAddressOverride = "192.168.1.50"
        val client = HttpClient(CIO)
        try {
            val response = client.get("http://127.0.0.1:$port/api/chats") {
                header(HttpHeaders.Authorization, "Bearer $token")
            }
            assertEquals(HttpStatusCode.Forbidden, response.status)
        } finally {
            mcp.authPeerAddressOverride = null
            workspaceStore.save(
                workspaceStore.load().copy(
                    networkAccessEnabled = false,
                    networkAccessTailscaleOnly = true,
                ),
            )
            client.close()
        }
    }

    @Test
    fun tailscaleOnlyAllowsTailscalePeerWithToken() = runBlocking {
        workspaceStore.save(
            workspaceStore.load().copy(
                networkAccessEnabled = true,
                networkAccessTailscaleOnly = true,
            ),
        )
        mcp.authPeerAddressOverride = "100.72.168.32"
        val client = HttpClient(CIO)
        try {
            val response = client.get("http://127.0.0.1:$port/api/chats") {
                header(HttpHeaders.Authorization, "Bearer $token")
            }
            assertEquals(HttpStatusCode.OK, response.status)
        } finally {
            mcp.authPeerAddressOverride = null
            workspaceStore.save(
                workspaceStore.load().copy(
                    networkAccessEnabled = false,
                    networkAccessTailscaleOnly = true,
                ),
            )
            client.close()
        }
    }

    @Test
    fun projectsReturnsConfiguredNames() = runBlocking {
        val client = HttpClient(CIO)
        try {
            val response = client.get("http://127.0.0.1:$port/api/projects")
            assertEquals(HttpStatusCode.OK, response.status)
            val body = response.bodyAsText()
            assertTrue(body.contains("\"name\":\"Demo Project\""), body)
            assertTrue(body.contains("\"id\":\"demo\""), body)
            assertTrue(!body.contains("/tmp/demo"), "web API must not expose filesystem paths")
        } finally {
            client.close()
        }
    }

    @Test
    fun hostsEndpointReturnsKnownHostsAndHonorsRefreshQuery() = runBlocking {
        agents.setKnownHosts(
            listOf(
                KnownHost(
                    token = "otherHost",
                    displayName = "Other Host",
                    sshTarget = "alice@other-host",
                    address = "100.64.0.9",
                    user = "alice",
                    port = 2222,
                    os = "linux",
                    sources = listOf(KnownHostSource.SavedSsh, KnownHostSource.Tailscale),
                ),
            ),
        )
        val client = HttpClient(CIO)
        try {
            val response = client.get("http://127.0.0.1:$port/api/hosts?refresh=true")
            assertEquals(HttpStatusCode.OK, response.status)
            assertEquals(true, agents.lastKnownHostsForceRefresh)
            val body = response.bodyAsText()
            assertTrue(body.contains("\"token\":\"otherHost\""), body)
            assertTrue(body.contains("\"sshTarget\":\"alice@other-host\""), body)
            assertTrue(body.contains("\"port\":2222"), body)
            assertTrue(body.contains("\"SavedSsh\""), body)
            assertTrue(body.contains("\"Tailscale\""), body)
        } finally {
            client.close()
        }
    }

    @Test
    fun slashCommandsIncludesNativeGoalForCodex() = runBlocking {
        val client = HttpClient(CIO)
        try {
            val response = client.get("http://127.0.0.1:$port/api/slash-commands?agent=Codex")
            assertEquals(HttpStatusCode.OK, response.status)
            val body = response.bodyAsText()
            assertTrue(body.contains("\"name\":\"goal\""), body)
            assertTrue(body.contains("\"name\":\"review\""), body)
        } finally {
            client.close()
        }
    }

    @Test
    fun slashCommandsIncludesUserInvocableSkillsAndResolvesProjectId() = runBlocking {
        agents.setSkills(
            listOf(
                AgentSkill("gh-ship-pr", "Ship a PR end-to-end", "/Users/test/.agents/skills/gh-ship-pr/SKILL.md"),
                AgentSkill("review", "Duplicate of provider command", "/Users/test/.agents/skills/review/SKILL.md"),
                AgentSkill("internal-only", "Hidden reference", "/Users/test/.agents/skills/internal/SKILL.md", userInvocable = false),
            ),
        )
        val client = HttpClient(CIO)
        try {
            val response = client.get("http://127.0.0.1:$port/api/slash-commands?agent=Codex&projectId=demo")
            assertEquals(HttpStatusCode.OK, response.status)
            val body = response.bodyAsText()
            assertEquals(AgentKind.Codex to "/tmp/demo", agents.lastSkillsRequest)
            assertTrue(body.contains("\"name\":\"gh-ship-pr\""), body)
            assertTrue(body.contains("\"kind\":\"skill\""), body)
            assertFalse(body.contains("\"name\":\"internal-only\""), body)
            assertEquals(1, Regex("\"name\":\"review\"").findAll(body).count(), body)
        } finally {
            client.close()
        }
    }

    @Test
    fun slashCommandsUseExistingChatRuntimeAndWorktree() = runBlocking {
        agents.addTask(
            AgentTask(
                id = "acp-ollama",
                title = "Ollama chat",
                prompt = "hello",
                agent = AgentKind.Ollama,
                localRuntime = LocalAgentRuntime.Goose,
                projectId = "demo",
                cwd = "/tmp/demo",
                originDir = "/tmp/demo",
                worktreePath = "/tmp/demo-worktree",
                status = AgentStatus.Working,
                lane = AgentLaneKind.Acp,
                createdAtMillis = 3,
            ),
        )
        val client = HttpClient(CIO)
        try {
            // The chat's saved runtime (Goose) and worktree win over the provider default.
            val response = client.get(
                "http://127.0.0.1:$port/api/slash-commands?agent=Ollama&projectId=demo&taskId=acp-ollama",
            )
            assertEquals(HttpStatusCode.OK, response.status)
            assertEquals(AgentKind.Goose to "/tmp/demo-worktree", agents.lastSkillsRequest)
        } finally {
            client.close()
        }
    }

    @Test
    fun startChatAttachesReferencedSkillsAndOrchestrationMcp() = runBlocking {
        val shipPr = AgentSkill("gh-ship-pr", "Ship a PR", "/Users/test/.agents/skills/gh-ship-pr/SKILL.md")
        val loop = AgentSkill("andy-loop", "Run an agent loop", "/Users/test/.gemini/antigravity-cli/skills/andy-loop/SKILL.md")
        val internal = AgentSkill(
            "internal-only",
            "Hidden reference",
            "/Users/test/.agents/skills/internal/SKILL.md",
            userInvocable = false,
        )
        agents.setSkills(listOf(shipPr, loop, internal))
        val client = HttpClient(CIO)
        try {
            val startResp = client.post("http://127.0.0.1:$port/api/chats/start") {
                header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                setBody("""{"prompt":"/gh-ship-pr ship #42","agent":"Codex","projectId":"demo"}""")
            }
            assertEquals(HttpStatusCode.OK, startResp.status)
            val draft = agents.lastDraft ?: error("expected draft")
            assertEquals(listOf(shipPr), draft.skills)
            assertFalse(draft.attachAndyMcp)

            val loopResp = client.post("http://127.0.0.1:$port/api/chats/start") {
                header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                setBody("""{"prompt":"/andy-loop watch ci","agent":"Codex","projectId":"demo"}""")
            }
            assertEquals(HttpStatusCode.OK, loopResp.status)
            val loopDraft = agents.lastDraft ?: error("expected loop draft")
            assertEquals(listOf(loop), loopDraft.skills)
            assertTrue(loopDraft.attachAndyMcp)

            // A typed token for a non user-invocable skill must not attach it.
            val hiddenResp = client.post("http://127.0.0.1:$port/api/chats/start") {
                header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                setBody("""{"prompt":"/internal-only explain","agent":"Codex","projectId":"demo"}""")
            }
            assertEquals(HttpStatusCode.OK, hiddenResp.status)
            val hiddenDraft = agents.lastDraft ?: error("expected hidden draft")
            assertEquals(emptyList(), hiddenDraft.skills)
        } finally {
            client.close()
        }
    }

    @Test
    fun replyAttachesReferencedSkills() = runBlocking {
        val shipPr = AgentSkill("gh-ship-pr", "Ship a PR", "/Users/test/.agents/skills/gh-ship-pr/SKILL.md")
        agents.setSkills(listOf(shipPr))
        val client = HttpClient(CIO)
        try {
            val response = client.post("http://127.0.0.1:$port/api/chats/acp-1/reply") {
                header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                setBody("""{"message":"/gh-ship-pr check checks"}""")
            }
            assertEquals(HttpStatusCode.OK, response.status)
            assertEquals(listOf(shipPr), agents.lastResumeSkills)
        } finally {
            client.close()
        }
    }

    @Test
    fun websocketStaysOpenAfterTerminalStatus() = runBlocking {
        val client = HttpClient(CIO) { install(WebSockets) }
        try {
            client.webSocket(
                method = io.ktor.http.HttpMethod.Get,
                host = "127.0.0.1",
                port = port,
                path = "/ws/chats/acp-1",
                request = {
                    header(HttpHeaders.SecWebSocketProtocol, "bearer.$token")
                },
            ) {
                val first = (incoming.receive() as Frame.Text).readText()
                assertTrue(first.contains("\"replaceFrom\":0"), first)
                agents.setStatus("acp-1", AgentStatus.Done)
                val terminal = withTimeout(5_000) {
                    var text: String? = null
                    while (text == null || !text.contains("\"done\":true")) {
                        text = (incoming.receive() as Frame.Text).readText()
                    }
                    text
                }
                assertTrue(terminal.contains("\"terminalStatus\":\"terminal\""), terminal)
                // Socket must remain usable for a follow-up turn (no auto-close on Done).
                agents.setStatus("acp-1", AgentStatus.Working)
                val followUp = withTimeout(5_000) {
                    (incoming.receive() as Frame.Text).readText()
                }
                assertTrue(followUp.contains("\"taskId\":\"acp-1\""), followUp)
                assertNull(withTimeoutOrNull(200) { closeReason.await() })
            }
        } finally {
            client.close()
        }
    }

    @Test
    fun restRejectsQueryTokenOutsideWebSocket() {
        // Non-loopback auth decision must ignore ?token= on REST/MCP paths.
        assertNull(
            extractAccessToken(
                authorizationHeader = null,
                path = "/api/chats",
                queryToken = token,
            ),
        )
        assertNull(
            extractAccessToken(
                authorizationHeader = null,
                path = "/mcp-http",
                queryToken = token,
            ),
        )
        assertEquals(
            token,
            extractAccessToken(
                authorizationHeader = null,
                path = "/ws/chats/acp-1",
                queryToken = token,
            ),
        )
    }

    @Test
    fun loginCodeExchangesForFullSession() = runBlocking {
        workspaceStore.save(workspaceStore.load().copy(networkAccessEnabled = true))
        val code = mcp.createNetworkLoginCode()
        assertTrue(code.isNotBlank())
        val client = HttpClient(CIO) {
            install(io.ktor.client.plugins.HttpTimeout) {
                requestTimeoutMillis = 3_000
            }
        }
        try {
            val response = client.post("http://127.0.0.1:$port/api/auth/login") {
                contentType(ContentType.Application.Json)
                setBody("""{"code":"$code"}""")
            }
            assertEquals(HttpStatusCode.OK, response.status)
            val body = response.bodyAsText()
            assertTrue(body.contains("sessionToken"), body)
            assertTrue(body.contains("\"scope\":\"full\"") || body.contains("\"scope\": \"full\""), body)
            val session = Regex(""""sessionToken"\s*:\s*"([^"]+)"""").find(body)?.groupValues?.get(1)
            assertTrue(!session.isNullOrBlank())
            val chatOk = client.get("http://127.0.0.1:$port/api/chats") {
                header(HttpHeaders.Authorization, "Bearer $session")
            }
            assertEquals(HttpStatusCode.OK, chatOk.status)
            // MCP SSE can hang on GET; scope coverage lives in NetworkAccessAuthTest.fullSessionCanAccessMcpScope.
        } finally {
            workspaceStore.save(workspaceStore.load().copy(networkAccessEnabled = false))
            client.close()
        }
    }

    @Test
    fun passwordLoginExchangesForFullSession() = runBlocking {
        val password = "memorable-test-password"
        val hash = mcp.hashNetworkAccessPassword(password)
        workspaceStore.save(
            workspaceStore.load().copy(
                networkAccessEnabled = true,
                networkAccessPasswordHash = hash,
            ),
        )
        val client = HttpClient(CIO) {
            install(io.ktor.client.plugins.HttpTimeout) {
                requestTimeoutMillis = 5_000
            }
        }
        try {
            val bad = client.post("http://127.0.0.1:$port/api/auth/login") {
                contentType(ContentType.Application.Json)
                setBody("""{"password":"wrong-password"}""")
            }
            assertEquals(HttpStatusCode.Unauthorized, bad.status)
            val response = client.post("http://127.0.0.1:$port/api/auth/login") {
                contentType(ContentType.Application.Json)
                setBody("""{"password":"$password"}""")
            }
            assertEquals(HttpStatusCode.OK, response.status)
            val body = response.bodyAsText()
            val session = Regex(""""sessionToken"\s*:\s*"([^"]+)"""").find(body)?.groupValues?.get(1)
            assertTrue(!session.isNullOrBlank())
            val chatOk = client.get("http://127.0.0.1:$port/api/chats") {
                header(HttpHeaders.Authorization, "Bearer $session")
            }
            assertEquals(HttpStatusCode.OK, chatOk.status)
        } finally {
            workspaceStore.save(
                workspaceStore.load().copy(
                    networkAccessEnabled = false,
                    networkAccessPasswordHash = "",
                ),
            )
            client.close()
        }
    }

    @Test
    fun passwordLoginPreservesExactWhitespace() = runBlocking {
        val password = "  padded password  "
        val hash = mcp.hashNetworkAccessPassword(password)
        workspaceStore.save(
            workspaceStore.load().copy(
                networkAccessEnabled = true,
                networkAccessPasswordHash = hash,
            ),
        )
        val client = HttpClient(CIO) {
            install(io.ktor.client.plugins.HttpTimeout) {
                requestTimeoutMillis = 5_000
            }
        }
        try {
            val trimmed = client.post("http://127.0.0.1:$port/api/auth/login") {
                contentType(ContentType.Application.Json)
                setBody("""{"password":"${password.trim()}"}""")
            }
            assertEquals(HttpStatusCode.Unauthorized, trimmed.status)
            val exact = client.post("http://127.0.0.1:$port/api/auth/login") {
                contentType(ContentType.Application.Json)
                setBody("""{"password":"$password"}""")
            }
            assertEquals(HttpStatusCode.OK, exact.status)
        } finally {
            workspaceStore.save(
                workspaceStore.load().copy(
                    networkAccessEnabled = false,
                    networkAccessPasswordHash = "",
                ),
            )
            client.close()
        }
    }

    @Test
    fun masterTokenGrantsApiWhenNetworkAccessOn() = runBlocking {
        workspaceStore.save(workspaceStore.load().copy(networkAccessEnabled = true))
        val client = HttpClient(CIO)
        try {
            val response = client.get("http://127.0.0.1:$port/api/chats") {
                header(HttpHeaders.Authorization, "Bearer $token")
            }
            assertEquals(HttpStatusCode.OK, response.status)
        } finally {
            workspaceStore.save(workspaceStore.load().copy(networkAccessEnabled = false))
            client.close()
        }
    }

    private fun ephemeralPort(): Int =
        ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")).use { it.localPort }

    private object StubDevices : DeviceService {
        override suspend fun discoverSdk() = SdkDiscovery(null, null, null, null, null)
        override suspend fun listDevices() = emptyList<app.andy.model.AndroidDevice>()
        override suspend fun shell(serial: String, command: List<String>) = CommandResult.success()
        override suspend fun pair(host: String, port: Int, code: String) = CommandResult.failure("unused")
        override suspend fun connect(host: String, port: Int) = CommandResult.failure("unused")
        override suspend fun disconnect(serial: String) = CommandResult.failure("unused")
        override suspend fun listMdnsServices(): List<MdnsService> = emptyList()
        override suspend fun mdnsAvailable() = false
        override suspend fun generatePairingQr(content: String): ByteArray? = null
    }

    private object StubMirror : MirrorEngine {
        override val session = MutableStateFlow<MirrorSession?>(null)
        override val frames: Flow<MirrorFrame> = emptyFlow()
        override val status = flowOf("stopped")
        override suspend fun connect(serial: String, config: MirrorVideoConfig) = CommandResult.failure("unused")
        override suspend fun disconnect(immediate: Boolean) = Unit
        override suspend fun sendInput(input: MirrorInput) = CommandResult.failure("unused")
        override suspend fun screenshot(serial: String): ByteArray? = null
    }

    private object FakeActionConfig : ActionConfigStore {
        override suspend fun load(): ActionsConfig = ActionsConfig(
            projects = listOf(
                ActionProject(
                    id = "demo",
                    name = "Demo Project",
                    contextDir = "/tmp/demo",
                ),
            ),
        )

        override suspend fun save(config: ActionsConfig) = Unit
    }

    private class FakeAgentRuns : AgentRunService by UnavailableAgentRunService {
        private val acp = AgentTask(
            id = "acp-1",
            title = "ACP chat",
            prompt = "hello",
            agent = AgentKind.Codex,
            projectId = "demo",
            cwd = "/tmp/demo",
            originDir = "/tmp/demo",
            status = AgentStatus.Working,
            lane = AgentLaneKind.Acp,
            createdAtMillis = 1,
        )
        private val term = AgentTask(
            id = "term-1",
            title = "Terminal chat",
            prompt = "hello",
            agent = AgentKind.Antigravity,
            status = AgentStatus.Working,
            lane = AgentLaneKind.Terminal,
            createdAtMillis = 2,
        )
        private val _tasks = MutableStateFlow(listOf(acp, term))
        override val tasks: StateFlow<List<AgentTask>> = _tasks
        private val eventFlows = mutableMapOf<String, MutableStateFlow<List<app.andy.model.AgentEvent>>>()
        private val slash = MutableStateFlow(
            listOf(AgentSlashCommand("review", "provider review command")),
        )
        private val skillsFlow = MutableStateFlow<List<AgentSkill>>(emptyList())
        var lastSkillsRequest: Pair<AgentKind, String?>? = null
        var lastDraft: AgentTaskDraft? = null
        var lastResumeSkills: List<AgentSkill> = emptyList()
        private val _providerModels = MutableStateFlow<Map<AgentKind, List<AgentModelOption>>>(emptyMap())
        override val providerModels = _providerModels
        private val _providerDefaults = MutableStateFlow<Map<AgentKind, AgentProviderDefaults>>(emptyMap())
        override val providerDefaults = _providerDefaults
        private val _knownHosts = MutableStateFlow<List<KnownHost>>(emptyList())
        override val knownHosts = _knownHosts
        var lastKnownHostsForceRefresh: Boolean? = null

        fun setKnownHosts(hosts: List<KnownHost>) {
            _knownHosts.value = hosts
        }

        override suspend fun loadKnownHosts(forceRefresh: Boolean): List<KnownHost> {
            lastKnownHostsForceRefresh = forceRefresh
            return _knownHosts.value
        }

        fun setSkills(skills: List<AgentSkill>) {
            skillsFlow.value = skills
        }

        fun addTask(task: AgentTask) {
            _tasks.value = _tasks.value + task
        }

        fun setProviderModels(models: Pair<AgentKind, List<AgentModelOption>>) {
            _providerModels.value = mapOf(models)
        }

        fun setProviderDefaults(defaults: Pair<AgentKind, AgentProviderDefaults>) {
            _providerDefaults.value = mapOf(defaults)
        }

        override fun events(taskId: String) =
            eventFlows.getOrPut(taskId) { MutableStateFlow(emptyList()) }

        override fun skills(agent: AgentKind, directory: String?): StateFlow<List<AgentSkill>> {
            lastSkillsRequest = agent to directory
            return skillsFlow
        }

        override suspend fun loadSkills(agent: AgentKind, directory: String?): List<AgentSkill> =
            skills(agent, directory).value

        override fun slashCommands(agent: AgentKind, directory: String?) = slash

        override fun refreshSlashCommands(agent: AgentKind, directory: String?) = Unit

        fun setStatus(taskId: String, status: AgentStatus) {
            _tasks.value = _tasks.value.map { task ->
                if (task.id == taskId) task.copy(status = status) else task
            }
        }

        fun setArchived(taskId: String, archived: Boolean) {
            _tasks.value = _tasks.value.map { task ->
                if (task.id == taskId) task.copy(archived = archived) else task
            }
        }

        fun setError(taskId: String, status: AgentStatus, errorMessage: String?) {
            _tasks.value = _tasks.value.map { task ->
                if (task.id == taskId) {
                    task.copy(status = status, errorMessage = errorMessage)
                } else {
                    task
                }
            }
        }

        var lastProviderLogin: AgentKind? = null
        override suspend fun openProviderLogin(agent: AgentKind): CommandResult {
            lastProviderLogin = agent
            return CommandResult.success(app.andy.model.providerLoginOpenedMessage(agent))
        }

        fun setUserInput(taskId: String, request: AgentUserInputRequest?) {
            _tasks.value = _tasks.value.map { task ->
                if (task.id == taskId) {
                    task.copy(
                        status = if (request != null) AgentStatus.Blocked else task.status,
                        userInputRequest = request,
                    )
                } else {
                    task
                }
            }
        }

        override fun respondToUserInput(taskId: String, requestId: String, answers: Map<String, String>) {
            val task = _tasks.value.firstOrNull { it.id == taskId } ?: return
            val request = task.userInputRequest?.takeIf { it.id == requestId } ?: return
            if (request.questions.any { answers[it.id].isNullOrBlank() }) return
            _tasks.value = _tasks.value.map {
                if (it.id == taskId) {
                    it.copy(status = AgentStatus.Working, userInputRequest = null)
                } else {
                    it
                }
            }
        }

        override fun updatePlanMode(taskId: String, planMode: Boolean) {
            _tasks.value = _tasks.value.map { task ->
                if (task.id == taskId) task.copy(planMode = planMode) else task
            }
        }

        var lastResume: Pair<String, String>? = null
        override suspend fun resumePrepared(
            taskId: String,
            followUp: String,
            imagePaths: List<String>,
            skills: List<AgentSkill>,
            contextBundleIds: List<String>,
            provenance: app.andy.model.AgentContextualProvenance?,
            attachments: List<app.andy.model.AgentAttachment>,
        ): Result<Unit> {
            resume(taskId, followUp, imagePaths, skills, contextBundleIds, provenance, attachments)
            return Result.success(Unit)
        }

        override fun resume(
            taskId: String,
            followUp: String,
            imagePaths: List<String>,
            skills: List<app.andy.model.AgentSkill>,
            contextBundleIds: List<String>,
            provenance: app.andy.model.AgentContextualProvenance?,
        attachments: List<app.andy.model.AgentAttachment>,
        ) {
            lastResume = taskId to followUp
            lastResumeSkills = skills
            _tasks.value = _tasks.value.map { task ->
                if (task.id == taskId) {
                    task.copy(status = AgentStatus.Working, planMode = false)
                } else {
                    task
                }
            }
        }

        fun setPlanMode(taskId: String, planMode: Boolean) {
            _tasks.value = _tasks.value.map { task ->
                if (task.id == taskId) task.copy(planMode = planMode, status = AgentStatus.Done) else task
            }
        }

        override suspend fun createAndStart(draft: AgentTaskDraft): AgentTask {
            lastDraft = draft
            val started = AgentTask(
                id = "started-${_tasks.value.size + 1}",
                title = draft.title,
                prompt = draft.prompt,
                agent = draft.agent,
                localRuntime = draft.localRuntime,
                projectId = draft.projectId,
                cwd = draft.directory,
                originDir = draft.directory,
                attachAndyMcp = draft.attachAndyMcp,
                autonomy = draft.autonomy,
                model = draft.model,
                skills = draft.skills,
                status = AgentStatus.Working,
                lane = AgentLaneKind.Acp,
                createdAtMillis = 10,
            )
            _tasks.value = _tasks.value + started
            return started
        }
    }
}

