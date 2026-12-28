package app.andy.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AgentSubagentsTest {
    @Test
    fun collectsNativeSubagentCallsWithLiveStatesAndBadgeCopy() {
        val events = listOf(
            AgentEvent.ToolCall(
                atMillis = 100,
                toolName = "Task",
                summary = "description=Auth audit, prompt=Audit auth routes, subagent_type=explore",
                detail = """{"description":"Auth audit","prompt":"Audit auth routes\nCheck JWT expiry","subagent_type":"explore"}""",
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
                    - **prompt:**
                      ```
                      Map billing webhooks across stripe and apple
                      ```
                    - **subagent type:** generalPurpose

                    ### Output
                    Found 3 webhook handlers in `BillingController.kt`.
                """.trimIndent(),
                toolCallId = "call-2",
                state = AgentToolState.Completed,
                startedAtMillis = 200,
                endedAtMillis = 450,
            ),
            AgentEvent.ToolCall(
                atMillis = 300,
                toolName = "spawn_agent",
                summary = "agent_type=explorer, message=Check flaky UI tests",
                detail = """{"name":"Test Scout","agent_type":"explorer","message":"Check flaky UI tests"}""",
                toolCallId = "call-3",
                state = AgentToolState.Failed,
                startedAtMillis = 300,
                endedAtMillis = 390,
            ),
        )

        val summary = AgentSubagents.collect(
            events = events,
            knownTasks = emptyList(),
            currentTaskId = "task-parent",
        )

        assertEquals(3, summary.totalCount)
        assertEquals("3 agents", summary.badgeLabel)
        assertEquals("1 running", summary.statusHint)
        assertEquals("3 agents · 1 running, 1 done, 1 failed", summary.headerSubtitle)
        assertEquals(1, summary.runningCount)
        assertEquals(1, summary.doneCount)
        assertEquals(1, summary.failedCount)

        val first = summary.entries[0]
        assertEquals("call-1", first.id)
        assertEquals("Auth audit", first.name)
        assertEquals("explorer", first.type)
        assertEquals(SubagentStatus.Running, first.status)
        assertEquals("Audit auth routes\nCheck JWT expiry", first.instructions)
        assertNull(first.output)

        val second = summary.entries[1]
        assertEquals("call-2", second.id)
        assertEquals("Billing mapper", second.name)
        assertEquals("generalPurpose", second.type)
        assertEquals(SubagentStatus.Done, second.status)
        assertEquals("Map billing webhooks across stripe and apple", second.instructions)
        assertEquals("Found 3 webhook handlers in `BillingController.kt`.", second.output)
        assertEquals(450L, second.endedAtMillis)

        val third = summary.entries[2]
        assertEquals("call-3", third.id)
        assertEquals("Test Scout", third.name)
        assertEquals("explorer", third.type)
        assertEquals(SubagentStatus.Failed, third.status)
        assertTrue(third.errorMessage != null)
    }

    @Test
    fun linkedChildTaskStatusOverridesCompletedChatStartToolCall() {
        val parentId = "task-parent0001"
        val childRunning = AgentTask(
            id = "task-child00001",
            title = "Advisor",
            prompt = "Review the architecture for race conditions",
            agent = AgentKind.Codex,
            projectId = "proj-1",
            parentChatTaskId = parentId,
            status = AgentStatus.Working,
            createdAtMillis = 1_000,
            startedAtMillis = 1_050,
            model = "openai/o3",
        )
        val childBlocked = AgentTask(
            id = "task-child00002",
            title = "Migration worker",
            prompt = "Migrate database schema",
            agent = AgentKind.ClaudeCode,
            projectId = "proj-1",
            parentChatTaskId = parentId,
            status = AgentStatus.Blocked,
            createdAtMillis = 2_000,
            startedAtMillis = 2_050,
            branchName = "worker/db-migration",
        )
        val events = listOf(
            AgentEvent.ToolCall(
                atMillis = 1_000,
                toolName = "Andy MCP · chat start",
                summary = "prompt=Review the architecture, agent=Codex, title=Advisor",
                detail = """{"prompt":"Review the architecture","agent":"Codex","title":"Advisor"}""",
                toolCallId = "mcp-1",
                // chat.start itself finishes immediately even while the child chat is still Working
                state = AgentToolState.Completed,
            ),
            AgentEvent.ToolResult(
                atMillis = 1_010,
                toolName = "Andy MCP · chat start",
                summary = "id=task-child00001, status=Working",
                detail = """{"id":"task-child00001","status":"Working"}""",
                isError = false,
            ),
        )

        val summary = AgentSubagents.collect(
            events = events,
            knownTasks = listOf(childRunning, childBlocked),
            currentTaskId = parentId,
        )

        // childRunning matched via tool call, childBlocked added via parentChatTaskId without duplicates
        assertEquals(2, summary.totalCount)
        assertTrue(summary.unpairedResults.isEmpty())
        assertEquals("2 agents", summary.badgeLabel)
        assertEquals("1 running · 1 needs input", summary.statusHint)

        val first = summary.entries[0]
        assertEquals("task-child00001", first.id)
        assertEquals("task-child00001", first.linkedTaskId)
        assertEquals("proj-1", first.linkedProjectId)
        assertEquals(AgentKind.Codex, first.linkedAgent)
        assertEquals("o3", first.modelLabel)
        assertEquals(SubagentStatus.Running, first.status)

        val second = summary.entries[1]
        assertEquals("task-child00002", second.id)
        assertEquals(SubagentStatus.NeedsInput, second.status)
        assertEquals("worker/db-migration", second.branchName)
    }

    @Test
    fun singleAgentUsesSingularBadgeLabel() {
        val events = listOf(
            AgentEvent.ToolCall(
                atMillis = 10,
                toolName = "invoke_subagent",
                summary = "prompt=Explore codebase",
                detail = """{"name":"Explorer","prompt":"Explore codebase"}""",
                toolCallId = "sub-1",
                state = AgentToolState.Completed,
            ),
        )

        val summary = AgentSubagents.collect(events, emptyList(), currentTaskId = null)
        assertEquals(1, summary.totalCount)
        assertEquals("1 agent", summary.badgeLabel)
        assertEquals("done", summary.statusHint)
    }

    @Test
    fun doesNotPairLoneResultToDifferentSpawnToolName() {
        val events = listOf(
            AgentEvent.ToolCall(
                atMillis = 100,
                toolName = "Task",
                summary = "description=First, prompt=First task, subagent_type=explore",
                detail = """{"description":"First","prompt":"First task","subagent_type":"explore"}""",
                toolCallId = "call-task",
                state = AgentToolState.InProgress,
            ),
            AgentEvent.ToolCall(
                atMillis = 200,
                toolName = "Agent",
                summary = "description=Second, prompt=Second agent, subagent_type=general",
                detail = """{"description":"Second","prompt":"Second agent","subagent_type":"general"}""",
                toolCallId = "call-agent",
                state = AgentToolState.InProgress,
            ),
            AgentEvent.ToolResult(
                atMillis = 300,
                toolName = "Agent",
                summary = "Second agent result",
                detail = "Second agent result",
                isError = false,
            ),
        )

        val summary = AgentSubagents.collect(events, knownTasks = emptyList(), currentTaskId = "task-parent")

        assertEquals(2, summary.totalCount)
        val taskEntry = summary.entries.first { it.id == "call-task" }
        assertEquals(SubagentStatus.Running, taskEntry.status)
        assertNull(taskEntry.output)

        val agentEntry = summary.entries.first { it.id == "call-agent" }
        assertEquals(SubagentStatus.Done, agentEntry.status)
        assertEquals("Second agent result", agentEntry.output)
    }

    @Test
    fun pairsLoneUnnamedResultOnlyWhenSingleCallRemains() {
        val unnamedResult = AgentEvent.ToolResult(
            atMillis = 300,
            toolName = null,
            summary = """{"id":"task-child00009","agent":"Codex","prompt":"First task"}""",
            detail = """{"id":"task-child00009","agent":"Codex","prompt":"First task"}""",
            isError = false,
        )
        val firstCall = AgentEvent.ToolCall(
            atMillis = 100,
            toolName = "Task",
            summary = "description=First, prompt=First task, subagent_type=explore",
            detail = """{"description":"First","prompt":"First task","subagent_type":"explore"}""",
            toolCallId = "call-1",
            state = AgentToolState.InProgress,
        )
        val secondCall = AgentEvent.ToolCall(
            atMillis = 200,
            toolName = "Agent",
            summary = "description=Second, prompt=Second agent, subagent_type=general",
            detail = """{"description":"Second","prompt":"Second agent","subagent_type":"general"}""",
            toolCallId = "call-2",
            state = AgentToolState.InProgress,
        )

        // Two outstanding calls with an unnamed result: do not guess which call it belongs to.
        val ambiguous = AgentSubagents.collect(listOf(firstCall, secondCall, unnamedResult), emptyList(), "task-parent")
        assertTrue(ambiguous.entries.all { it.status == SubagentStatus.Running })

        // Only one outstanding call and result omitted its tool name: safe to pair.
        val singleCall = AgentSubagents.collect(listOf(firstCall, unnamedResult), emptyList(), "task-parent")
        assertEquals(SubagentStatus.Done, singleCall.entries.single().status)
    }

    @Test
    fun doesNotPairSameNameResultWhenParallelCallsOutstanding() {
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
                summary = "Frontend audit result",
                detail = "Frontend audit result",
                isError = false,
            ),
        )

        val summary = AgentSubagents.collect(events, knownTasks = emptyList(), currentTaskId = "task-parent")

        assertEquals(2, summary.totalCount)
        assertEquals("2 agents", summary.badgeLabel)
        val backend = summary.entries.first { it.id == "call-backend" }
        assertEquals(SubagentStatus.Running, backend.status)
        assertNull(backend.output)
        val frontend = summary.entries.first { it.id == "call-frontend" }
        assertEquals(SubagentStatus.Running, frontend.status)
        assertNull(frontend.output)

        // Ambiguous result is preserved for inspection rather than attached to the wrong agent or dropped.
        assertEquals(1, summary.unpairedResults.size)
        assertEquals("Frontend audit result", summary.unpairedResults.single().output)
        assertEquals(SubagentStatus.Done, summary.unpairedResults.single().status)
    }

    @Test
    fun ignoresNonSpawnToolCalls() {
        val events = listOf(
            AgentEvent.ToolCall(atMillis = 1, toolName = "Read", summary = "src/Main.kt", detail = "src/Main.kt"),
            AgentEvent.ToolCall(atMillis = 2, toolName = "Grep", summary = "pattern=foo", detail = "pattern=foo"),
        )

        val summary = AgentSubagents.collect(events, emptyList(), currentTaskId = "task-1")
        assertTrue(summary.isEmpty)
        assertNull(summary.statusHint)
    }
}
