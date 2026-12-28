package app.andy.desktop.service.agents

import app.andy.model.ActionsConfig
import app.andy.model.AgentKind
import app.andy.model.AgentStatus
import app.andy.model.AgentTask
import app.andy.model.KnownHost
import app.andy.model.KnownHostSource
import app.andy.model.WorkspaceState
import app.andy.service.ActionConfigStore
import app.andy.service.CommandResult
import app.andy.service.McpServerService
import app.andy.service.WorkspaceStore
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class KnownHostFollowUpMcpTest {
    @Test
    fun retryWithReferencedHostEnablesMcpAndResolvesHostHints() = runBlocking {
        val root = Files.createTempDirectory("andy-host-retry").toFile()
        val store = DesktopAgentTaskStore(File(root, "agents.db"))
        val taskId = "chat-host-retry"
        val seeded = AgentTask(
            id = taskId,
            title = "host retry",
            prompt = "check disk space on #buildbox",
            agent = AgentKind.ClaudeCode,
            cwd = root.absolutePath,
            originDir = root.absolutePath,
            status = AgentStatus.Error,
            attachAndyMcp = false,
            createdAtMillis = 1,
            startedAtMillis = 2,
            finishedAtMillis = 3,
            exitCode = 1,
        )
        store.save(AgentStoreState(tasks = listOf(seeded), legacyTranscriptChatsArchived = true))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val knownHost = KnownHost(
            token = "buildbox",
            displayName = "buildbox",
            sshTarget = "ada@buildbox",
            sources = listOf(KnownHostSource.SavedSsh),
        )
        val service = DesktopAgentRunService(
            scope = scope,
            store = store,
            locator = AgentCliLocator(),
            adapters = mapOf(AgentKind.ClaudeCode to ClaudeCodeAdapter()),
            worktrees = WorktreeManager(File(root, "worktrees")),
            mcp = FakeMcpServer,
            workspaceStore = FakeWorkspaceStore,
            actionConfig = FakeActionConfigStore,
            enableProbes = false,
            terminalMode = AgentTerminalMode.DirectPty,
            knownHostsProvider = { listOf(knownHost) },
        )
        try {
            service.tasks.first { tasks -> tasks.any { it.id == taskId } }
            service.retry(taskId)

            val retried = service.tasks.value.single { it.id == taskId }
            assertTrue(retried.attachAndyMcp, "expected retry with #host to attach Andy MCP")
            assertEquals(listOf("buildbox"), retried.hostHints.map { it.token })
        } finally {
            runCatching { service.close() }
            scope.cancel()
            root.deleteRecursively()
        }
    }

    @Test
    fun hostHintsSurviveStoreReload() = runBlocking {
        val root = Files.createTempDirectory("andy-host-store").toFile()
        val store = DesktopAgentTaskStore(File(root, "agents.db"))
        val taskId = "chat-host-persisted"
        val knownHost = KnownHost(
            token = "buildbox",
            displayName = "Build Box",
            sshTarget = "ada@buildbox",
            address = "100.64.0.5",
            user = "ada",
            port = 2222,
            os = "linux",
            sources = listOf(KnownHostSource.SavedSsh, KnownHostSource.Tailscale),
        )
        val seeded = AgentTask(
            id = taskId,
            title = "persisted host",
            prompt = "deploy to #buildbox",
            agent = AgentKind.ClaudeCode,
            cwd = root.absolutePath,
            originDir = root.absolutePath,
            status = AgentStatus.Done,
            attachAndyMcp = true,
            hostHints = listOf(knownHost),
            createdAtMillis = 1,
            startedAtMillis = 2,
            finishedAtMillis = 3,
        )
        store.save(AgentStoreState(tasks = listOf(seeded), legacyTranscriptChatsArchived = true))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val service = DesktopAgentRunService(
            scope = scope,
            store = store,
            locator = AgentCliLocator(),
            adapters = mapOf(AgentKind.ClaudeCode to ClaudeCodeAdapter()),
            worktrees = WorktreeManager(File(root, "worktrees")),
            mcp = FakeMcpServer,
            workspaceStore = FakeWorkspaceStore,
            actionConfig = FakeActionConfigStore,
            enableProbes = false,
            terminalMode = AgentTerminalMode.DirectPty,
        )
        try {
            val loaded = service.tasks.first { tasks -> tasks.any { it.id == taskId } }.single { it.id == taskId }
            assertEquals(listOf(knownHost), loaded.hostHints)
        } finally {
            runCatching { service.close() }
            scope.cancel()
            root.deleteRecursively()
        }
    }

    private object FakeMcpServer : McpServerService {
        override val status = MutableStateFlow("stopped")
        override val running = MutableStateFlow(false)
        override suspend fun start(port: Int): CommandResult = CommandResult.success()
        override suspend fun stop(): CommandResult = CommandResult.success()
        override fun getSnippet(clientName: String, port: Int): String = ""
        override fun getClients(): List<String> = emptyList()
        override fun isAutoWriteSupported(clientName: String): Boolean = false
        override fun writeConfig(clientName: String, port: Int): Boolean = false
        override fun getToolNames(): List<String> = emptyList()
    }

    private object FakeWorkspaceStore : WorkspaceStore {
        override suspend fun load(): WorkspaceState = WorkspaceState()
        override suspend fun save(state: WorkspaceState) = Unit
    }

    private object FakeActionConfigStore : ActionConfigStore {
        override suspend fun load(): ActionsConfig = ActionsConfig()
        override suspend fun save(config: ActionsConfig) = Unit
    }
}
