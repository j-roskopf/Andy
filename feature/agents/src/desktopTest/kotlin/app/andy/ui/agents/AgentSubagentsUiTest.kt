package app.andy.ui.agents

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import app.andy.model.AgentEvent
import app.andy.model.AgentKind
import app.andy.model.AgentStatus
import app.andy.model.AgentSubagents
import app.andy.model.AgentTask
import app.andy.model.AgentToolState
import app.andy.service.OpenAgentTaskRequest
import app.andy.ui.components.LocalOpenAgentTask
import app.andy.ui.theme.AndyTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class AgentSubagentsUiTest {
    @Test
    fun clickingThreeAgentsPillOpensSubagentsListAndAllowsDrillingIntoNativeSubagent() =
        runSubagentsUiTest {
            val events = listOf(
                AgentEvent.ToolCall(
                    atMillis = 100,
                    toolName = "Task",
                    summary = "description=Auth audit, prompt=Audit auth routes, subagent_type=explore",
                    detail = """{"description":"Auth audit","prompt":"Audit auth routes for token leaks","subagent_type":"explore"}""",
                    toolCallId = "call-1",
                    state = AgentToolState.InProgress,
                    startedAtMillis = 100,
                ),
                AgentEvent.ToolCall(
                    atMillis = 200,
                    toolName = "Agent",
                    summary = "description=Billing mapper, prompt=Map billing webhooks, subagent_type=generalPurpose",
                    detail = """
                        ### Input
                        - **description:** Billing mapper
                        - **prompt:** Map billing webhooks
                        - **subagent type:** generalPurpose

                        ### Output
                        Mapped 4 Stripe webhook endpoints.
                    """.trimIndent(),
                    toolCallId = "call-2",
                    state = AgentToolState.Completed,
                    startedAtMillis = 200,
                    endedAtMillis = 320,
                ),
                AgentEvent.ToolCall(
                    atMillis = 300,
                    toolName = "spawn_agent",
                    summary = "agent_type=explorer, message=Check flaky UI tests",
                    detail = """{"name":"Test Scout","agent_type":"explorer","message":"Check flaky UI tests"}""",
                    toolCallId = "call-3",
                    state = AgentToolState.Failed,
                    startedAtMillis = 300,
                    endedAtMillis = 350,
                ),
            )
            val summary = AgentSubagents.collect(events, emptyList(), currentTaskId = "task-parent")
            var panelOpen by mutableStateOf(false)
            var selectedId by mutableStateOf<String?>(null)

            setContent {
                AndyTheme {
                    Row(Modifier.fillMaxSize()) {
                        Column(Modifier.weight(1f).fillMaxHeight()) {
                            SubagentsTriggerBar(
                                summary = summary,
                                panelOpen = panelOpen,
                                onClick = {
                                    panelOpen = !panelOpen
                                    if (!panelOpen) selectedId = null
                                },
                            )
                        }
                        if (panelOpen) {
                            SubagentsSidePane(
                                summary = summary,
                                selectedSubagentId = selectedId,
                                onSelectSubagent = { selectedId = it },
                                onClose = {
                                    panelOpen = false
                                    selectedId = null
                                },
                                knownTasks = emptyList(),
                                modifier = Modifier.width(380.dp).fillMaxHeight(),
                            )
                        }
                    }
                }
            }
            waitForIdle()

            onNodeWithTag("chat-subagents-trigger").assertIsDisplayed()
            onNodeWithText("3 agents").assertIsDisplayed()
            onNodeWithText("1 running").assertIsDisplayed()
            assertTrue(onAllNodesWithTag("subagents-side-pane").fetchSemanticsNodes().isEmpty())

            onNodeWithTag("chat-subagents-trigger").performClick()
            waitForIdle()

            onNodeWithTag("subagents-side-pane").assertIsDisplayed()
            onNodeWithTag("subagent-row-call-1").assertIsDisplayed()
            onNodeWithTag("subagent-row-call-2").assertIsDisplayed()
            onNodeWithTag("subagent-row-call-3").assertIsDisplayed()
            onNodeWithText("Auth audit").assertIsDisplayed()
            onNodeWithText("Billing mapper").assertIsDisplayed()
            onNodeWithText("Test Scout").assertIsDisplayed()

            onNodeWithTag("subagent-row-call-2").performClick()
            waitForIdle()

            onNodeWithTag("subagent-detail-call-2").assertIsDisplayed()
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithText("Map billing webhooks").fetchSemanticsNodes().isNotEmpty() &&
                    onAllNodesWithText("Mapped 4 Stripe webhook endpoints.").fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithText("Map billing webhooks").assertIsDisplayed()
            onNodeWithText("Mapped 4 Stripe webhook endpoints.").assertIsDisplayed()

            onNodeWithTag("subagent-detail-back").performClick()
            waitForIdle()

            onNodeWithTag("subagents-list").assertIsDisplayed()

            onNodeWithTag("chat-subagents-trigger").performClick()
            waitForIdle()

            assertTrue(onAllNodesWithTag("subagents-side-pane").fetchSemanticsNodes().isEmpty())
        }

    @Test
    fun clickingLinkedChildSubagentShowsOpenChatAction() =
        runSubagentsUiTest {
            val childTask = AgentTask(
                id = "task-child00001",
                title = "Security Advisor",
                prompt = "Inspect OAuth redirect handling",
                agent = AgentKind.Codex,
                projectId = "proj-42",
                parentChatTaskId = "task-parent0001",
                status = AgentStatus.Done,
                createdAtMillis = 1_000,
                startedAtMillis = 1_050,
                finishedAtMillis = 5_050,
                completedResultText = "No open redirects found.",
            )
            val summary = AgentSubagents.collect(
                events = emptyList(),
                knownTasks = listOf(childTask),
                currentTaskId = "task-parent0001",
            )
            var selectedId by mutableStateOf<String?>(null)
            var openedRequest by mutableStateOf<OpenAgentTaskRequest?>(null)

            setContent {
                AndyTheme {
                    CompositionLocalProvider(LocalOpenAgentTask provides { openedRequest = it }) {
                        SubagentsSidePane(
                            summary = summary,
                            selectedSubagentId = selectedId,
                            onSelectSubagent = { selectedId = it },
                            onClose = {},
                            knownTasks = listOf(childTask),
                            modifier = Modifier.width(380.dp).fillMaxHeight(),
                        )
                    }
                }
            }
            waitForIdle()

            onNodeWithTag("subagent-row-task-child00001").assertIsDisplayed()
            onNodeWithTag("subagent-row-task-child00001").performClick()
            waitForIdle()

            onNodeWithTag("subagent-detail-task-child00001").assertIsDisplayed()
            onNodeWithTag("subagent-open-chat").assertIsDisplayed()
            onNodeWithTag("subagent-open-chat").performClick()
            waitForIdle()

            assertEquals(OpenAgentTaskRequest("task-child00001", "proj-42"), openedRequest)
        }

    @Test
    fun transcriptSpawnRowClickInvokesOnOpenSubagentForNativeAgent() =
        runSubagentsUiTest {
            val events = listOf(
                AgentEvent.ToolCall(
                    atMillis = 100,
                    toolName = "Task",
                    summary = "description=Archimedes, prompt=Check caching, subagent_type=explore",
                    detail = """{"description":"Archimedes","prompt":"Check caching","subagent_type":"explore"}""",
                    toolCallId = "call-archimedes",
                    state = AgentToolState.Completed,
                ),
            )
            var openedSubagentId by mutableStateOf<String?>(null)

            setContent {
                AndyTheme {
                    AgentTranscript(
                        events = events,
                        isActive = false,
                        autoExpandToolSections = true,
                        onOpenSubagent = { openedSubagentId = it },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            waitForIdle()

            onNodeWithText("Archimedes").assertIsDisplayed()
            onNodeWithText("Archimedes").performClick()
            waitForIdle()

            assertEquals("call-archimedes", openedSubagentId)
        }

    @Test
    fun unpairedParallelResultStaysVisibleWithoutChangingAgentCount() =
        runSubagentsUiTest {
            val events = listOf(
                AgentEvent.ToolCall(
                    atMillis = 100,
                    toolName = "spawn_agent",
                    summary = "agent_type=explorer, message=Audit backend",
                    detail = """{"agent_type":"explorer","message":"Audit backend"}""",
                    toolCallId = "call-backend",
                    state = AgentToolState.InProgress,
                ),
                AgentEvent.ToolCall(
                    atMillis = 200,
                    toolName = "spawn_agent",
                    summary = "agent_type=explorer, message=Audit frontend",
                    detail = """{"agent_type":"explorer","message":"Audit frontend"}""",
                    toolCallId = "call-frontend",
                    state = AgentToolState.InProgress,
                ),
                AgentEvent.ToolResult(
                    atMillis = 300,
                    toolName = "spawn_agent",
                    summary = "Completed audit summary",
                    detail = "Frontend audit finished with no critical issues.",
                    isError = false,
                ),
            )
            val summary = AgentSubagents.collect(events, emptyList(), currentTaskId = "task-parent")
            val resultId = summary.unpairedResults.single().id
            var selectedId by mutableStateOf<String?>(null)

            setContent {
                AndyTheme {
                    SubagentsSidePane(
                        summary = summary,
                        selectedSubagentId = selectedId,
                        onSelectSubagent = { selectedId = it },
                        onClose = {},
                        knownTasks = emptyList(),
                        modifier = Modifier.width(380.dp).fillMaxHeight(),
                    )
                }
            }
            waitForIdle()

            onNodeWithText("2 agents", substring = true).assertIsDisplayed()
            onNodeWithTag("subagent-row-call-backend").assertIsDisplayed()
            onNodeWithTag("subagent-row-call-frontend").assertIsDisplayed()
            onNodeWithText("Unmatched results").assertIsDisplayed()
            onNodeWithTag("subagent-row-$resultId").assertIsDisplayed()

            onNodeWithTag("subagent-row-$resultId").performClick()
            waitForIdle()

            onNodeWithTag("subagent-detail-$resultId").assertIsDisplayed()
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithText("Frontend audit finished with no critical issues.", substring = true)
                    .fetchSemanticsNodes().isNotEmpty()
            }
        }

    /** Some existing async service tests can leave one failure queued in coroutines-test. */
    private fun runSubagentsUiTest(block: ComposeUiTest.() -> Unit) {
        try {
            runDesktopComposeUiTest(width = 1000, height = 700) { block() }
        } catch (error: IllegalStateException) {
            if (error.message?.contains("uncaught exceptions before the test started") != true) throw error
            runDesktopComposeUiTest(width = 1000, height = 700) { block() }
        }
    }
}
