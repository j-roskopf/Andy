package app.andy.desktop.service.webchat

import app.andy.model.WorkspaceState
import app.andy.service.WorkspaceStore
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.install
import io.ktor.server.cio.CIO as ServerCIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.websocket.WebSockets as ServerWebSockets
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class MacScreenHelperRoutesTest {
    @Test
    fun capabilitiesFocusAndDiagnosticsRoutesRequireAuthAndReturnJson() = runBlocking {
        val token = "test-master-token-123"
        val sessionStore = NetworkAccessSessionStore()
        val server = embeddedServer(ServerCIO, host = "127.0.0.1", port = 0) {
            install(ServerWebSockets)
            install(NetworkAccessAuthPlugin) {
                tokenProvider = { token }
                this.sessionStore = sessionStore
                networkAccessEnabledProvider = { true }
                tailscaleOnlyProvider = { false }
            }
            val store = object : WorkspaceStore {
                override val state: MutableStateFlow<WorkspaceState> = MutableStateFlow(WorkspaceState())
                override suspend fun load(): WorkspaceState = state.value
                override suspend fun save(state: WorkspaceState) {
                    this.state.value = state
                }
                override suspend fun update(transform: (WorkspaceState) -> WorkspaceState): WorkspaceState {
                    val next = transform(state.value)
                    state.value = next
                    return next
                }
            }
            installWebChatRoutes(
                agentRuns = { null },
                push = WebPushService(store, PushSubscriptionStore(File.createTempFile("push", ".json"))),
                networkAccess = NetworkAccessWebConfig(
                    masterTokenProvider = { token },
                    sessionStore = sessionStore,
                ),
            )
        }.start(wait = false)

        val port = server.engine.resolvedConnectors().first().port
        val client = HttpClient(CIO) {
            expectSuccess = false
            install(WebSockets)
        }
        try {
            // Unauthorized request rejected
            val unauth = client.get("http://127.0.0.1:$port/api/screen-helper/capabilities")
            assertEquals(HttpStatusCode.Unauthorized, unauth.status)

            // Authorized capabilities request succeeds with structured JSON
            val capsResp = client.get("http://127.0.0.1:$port/api/screen-helper/capabilities") {
                header(HttpHeaders.Authorization, "Bearer $token")
            }
            assertEquals(HttpStatusCode.OK, capsResp.status)
            val capsJson = Json.parseToJsonElement(capsResp.bodyAsText()).jsonObject
            assertNotNull(capsJson["supported"])
            assertNotNull(capsJson["addresses"])

            // Authorized focus request succeeds with structured JSON
            val focusResp = client.get("http://127.0.0.1:$port/api/screen-helper/focus") {
                header(HttpHeaders.Authorization, "Bearer $token")
            }
            assertEquals(HttpStatusCode.OK, focusResp.status)
            val focusJson = Json.parseToJsonElement(focusResp.bodyAsText()).jsonObject
            assertTrue(focusJson.containsKey("app") || focusJson.containsKey("error"))

            // Authorized diagnostics request succeeds
            val diagResp = client.get("http://127.0.0.1:$port/api/screen-helper/diagnostics") {
                header(HttpHeaders.Authorization, "Bearer $token")
            }
            assertEquals(HttpStatusCode.OK, diagResp.status)
            val diagJson = Json.parseToJsonElement(diagResp.bodyAsText()).jsonObject
            assertNotNull(diagJson["osName"])

            // Authorized focus WebSocket sends ready frame
            var sawReady = false
            client.webSocket("ws://127.0.0.1:$port/ws/screen-helper/focus?token=$token") {
                val first = incoming.receive() as Frame.Text
                val obj = Json.parseToJsonElement(first.readText()).jsonObject
                sawReady = obj["ok"]?.jsonPrimitive?.booleanOrNull == true &&
                    obj["stream"]?.jsonPrimitive?.content == "screen-focus"
            }
            assertTrue(sawReady)
        } finally {
            client.close()
            server.stop(200, 500)
        }
    }
}
