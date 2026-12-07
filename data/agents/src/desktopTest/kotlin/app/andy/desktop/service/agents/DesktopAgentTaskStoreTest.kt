package app.andy.desktop.service.agents

import app.andy.model.AgentAutonomy
import app.andy.model.AgentConnectionRecovery
import app.andy.model.AgentConnectionRecoveryReason
import app.andy.model.AgentContextualProvenance
import app.andy.model.AgentKind
import app.andy.model.AgentLaneKind
import app.andy.model.AgentReasoningEffort
import app.andy.model.AgentProviderDefaults
import app.andy.model.LocalAgentRuntime
import app.andy.model.AgentQueuedFollowUp
import app.andy.model.AgentSandboxMode
import app.andy.model.AgentSkill
import app.andy.model.AgentTask
import app.andy.model.AgentStatus
import app.andy.model.AgentUserInputOption
import app.andy.model.AgentUserInputOrigin
import app.andy.model.AgentUserInputQuestion
import app.andy.model.AgentUserInputRequest
import app.andy.model.AgentChangeSummary
import app.andy.model.AgentFileChange
import app.andy.model.AgentFileDiff
import app.andy.model.AgentThreadChangeSnapshot
import app.andy.model.ContextualActionKind
import app.andy.model.DiffLine
import app.andy.model.DiffLineKind
import app.andy.model.ProjectAgentProfile
import app.andy.model.ProjectPlanSnapshot
import app.andy.model.ProjectPlanVersion
import app.andy.model.ProjectReviewFinding
import app.andy.model.ProjectReviewFindingSeverity
import app.andy.model.ProjectReviewStatus
import app.andy.model.ProjectReviewVerdict
import app.andy.model.ProjectTask
import app.andy.model.ProjectTaskAttempt
import app.andy.model.ProjectTaskKind
import app.andy.model.ProjectTaskState
import app.andy.model.ProjectVerificationStatus
import app.andy.model.ProjectVerificationVerdict
import app.andy.model.ProjectWorkflowStage
import app.andy.model.ProjectWorkflowState
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class DesktopAgentTaskStoreTest {
    private fun withStore(block: suspend (DesktopAgentTaskStore) -> Unit) {
        val dir = File.createTempFile("andy-agents", null).also {
            it.delete()
            it.mkdirs()
        }
        try {
            runBlocking { block(DesktopAgentTaskStore(File(dir, "agents.db"))) }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun roundTripsTasks() = withStore { store ->
        val task = AgentTask(
            id = "task-abc",
            title = "fix the bug",
            prompt = "fix it\nwith newlines",
            agent = AgentKind.Codex,
            projectId = "proj-1",
            cwd = "/tmp/wt",
            originDir = "/tmp/repo",
            useWorktree = true,
            worktreePath = "/tmp/wt",
            branchName = "andy/codex/fix-abc",
            attachAndyMcp = true,
            autonomy = AgentAutonomy.Full,
            sandboxMode = AgentSandboxMode.None,
            planMode = true,
            completedPlanText = "1. Update the service\n2. Verify it",
            continuationPrompt = "Continue after the user picks a platform.",
            model = "gpt-5.6-sol",
            reasoningEffort = AgentReasoningEffort.ExtraHigh,
            imagePaths = listOf("/tmp/reference.png"),
            goal = "Ship the regression fix with coverage",
            queuedFollowUps = listOf(
                AgentQueuedFollowUp(
                    text = "run the verification suite next",
                    imagePaths = listOf("/tmp/next.png"),
                    skills = listOf(AgentSkill("verify", "", "/tmp/verify/SKILL.md")),
                ),
                AgentQueuedFollowUp(text = "then summarize the results"),
            ),
            userInputRequest = AgentUserInputRequest(
                id = "request-1",
                questions = listOf(
                    AgentUserInputQuestion(
                        id = "platform",
                        header = "Target",
                        question = "Which platform should v1 support?",
                        options = listOf(
                            AgentUserInputOption("Desktop", "Mac desktop only."),
                            AgentUserInputOption("Desktop + web", "Ship both surfaces."),
                        ),
                    ),
                ),
            ),
            maxBudgetUsd = 2.5,
            completedChanges = AgentThreadChangeSnapshot(
                summary = AgentChangeSummary(listOf(AgentFileChange("src/Main.kt", additions = 2, deletions = 1))),
                diffs = mapOf(
                    "src/Main.kt" to AgentFileDiff(
                        path = "src/Main.kt",
                        lines = listOf(
                            DiffLine(DiffLineKind.Deletion, "old", oldLineNumber = 1),
                            DiffLine(DiffLineKind.Addition, "new", newLineNumber = 1),
                        ),
                    ),
                ),
            ),
            status = AgentStatus.Blocked,
            vendorSessionId = "t-99",
            createdAtMillis = 111,
            startedAtMillis = 222,
            finishedAtMillis = 333,
            exitCode = 0,
            totalCostUsd = 0.42,
            inputTokens = 100,
            outputTokens = 200,
            contextTokens = 120_000,
            contextWindowTokens = 272_000,
            ownsWorktree = true,
            parentWorktreeTaskId = "task-parent-1",
            parentChatTaskId = "task-chat-parent",
            workflowTaskId = "build-1",
            workflowStage = ProjectWorkflowStage.Build,
            workflowAttempt = 2,
            completedResultText = "implemented the frozen plan",
            provenance = AgentContextualProvenance(
                sourceKind = ContextualActionKind.Kanban,
                kanbanCardId = "card-1",
            ),
        )
        store.save(AgentStoreState(tasks = listOf(task), binaryOverrides = mapOf("codex" to "/bin/codex"), maxConcurrent = 4))
        val loaded = store.load()
        // Diffs are deliberately left on disk; everything else round-trips verbatim.
        val expected = task.copy(
            completedChanges = task.completedChanges?.copy(diffs = emptyMap(), diffsHydrated = false),
        )
        assertEquals(listOf(expected), loaded.tasks)
        assertEquals(mapOf("codex" to "/bin/codex"), loaded.binaryOverrides)
        assertEquals(4, loaded.maxConcurrent)
        assertEquals(task.completedChanges?.diffs, store.loadCompletedDiffs("task-abc"))
    }

    @Test
    fun roundTripsFreeformOnlyDecisionQuestions() = withStore { store ->
        val task = AgentTask(
            id = "task-freeform",
            title = "collect input",
            prompt = "ask",
            agent = AgentKind.Antigravity,
            status = AgentStatus.Blocked,
            createdAtMillis = 1,
            userInputRequest = AgentUserInputRequest(
                id = "request-freeform",
                questions = listOf(
                    AgentUserInputQuestion(
                        id = "notes",
                        question = "Anything else we should know?",
                        options = emptyList(),
                        allowFreeform = true,
                    ),
                ),
            ),
        )

        store.save(AgentStoreState(tasks = listOf(task)))
        val loaded = store.load().tasks.single()

        assertEquals(task.userInputRequest, loaded.userInputRequest)
    }

    @Test
    fun legacyAcpCompanionQuestionsFoldIntoTheirBaseOnReload() = withStore { store ->
        val baseOptions = listOf(
            AgentUserInputOption("A"),
            AgentUserInputOption("B"),
            AgentUserInputOption("C"),
        )
        val task = AgentTask(
            id = "task-legacy-acp",
            title = "legacy card",
            prompt = "ask",
            agent = AgentKind.Antigravity,
            status = AgentStatus.Blocked,
            createdAtMillis = 1,
            userInputRequest = AgentUserInputRequest(
                id = "request-legacy",
                origin = AgentUserInputOrigin.AcpElicitation,
                questions = (1..3).flatMap { index ->
                    listOf(
                        AgentUserInputQuestion(
                            id = "q$index",
                            question = "Question $index",
                            options = baseOptions,
                            allowFreeform = false,
                        ),
                        // The shape older Andy builds persisted for Antigravity's companion.
                        AgentUserInputQuestion(
                            id = "q${index}_other",
                            header = "Other",
                            question = "Optional free-form answer to: Question $index",
                            options = emptyList(),
                            allowFreeform = true,
                        ),
                    )
                },
            ),
        )

        store.save(AgentStoreState(tasks = listOf(task)))
        val loaded = store.load().tasks.single().userInputRequest!!

        assertEquals(listOf("q1", "q2", "q3"), loaded.questions.map { it.id })
        assertTrue(loaded.questions.all { it.allowFreeform })
    }

    /** A task with completed changes, diffs included. */
    private fun taskWithDiffs(id: String, text: String = "new") = AgentTask(
        id = id,
        title = "t",
        prompt = "p",
        agent = AgentKind.Codex,
        cwd = "/tmp",
        originDir = "/tmp",
        status = AgentStatus.Done,
        createdAtMillis = 1,
        completedChanges = AgentThreadChangeSnapshot(
            summary = AgentChangeSummary(listOf(AgentFileChange("src/Main.kt", additions = 1, deletions = 0))),
            diffs = mapOf(
                "src/Main.kt" to AgentFileDiff(
                    path = "src/Main.kt",
                    lines = listOf(DiffLine(DiffLineKind.Addition, text, newLineNumber = 1)),
                ),
            ),
        ),
    )

    @Test
    fun savingASummaryOnlyTaskKeepsItsStoredDiffs() = withStore { store ->
        val task = taskWithDiffs("task-keep")
        store.save(AgentStoreState(tasks = listOf(task)))

        // Simulate the app's real cycle: load (summary-only), mutate something unrelated, save.
        val loaded = store.load().tasks.single()
        assertEquals(false, loaded.completedChanges?.diffsHydrated)
        assertTrue(loaded.completedChanges?.diffs.isNullOrEmpty())
        store.save(AgentStoreState(tasks = listOf(loaded.copy(unread = true, title = "renamed"))))

        assertEquals(task.completedChanges?.diffs, store.loadCompletedDiffs("task-keep"))
        val reloaded = store.load().tasks.single()
        assertEquals("renamed", reloaded.title)
        assertTrue(reloaded.unread)
        assertEquals(
            task.completedChanges?.summary,
            reloaded.completedChanges?.summary,
        )
    }

    @Test
    fun clearingCompletedChangesWritesThrough() = withStore { store ->
        store.save(AgentStoreState(tasks = listOf(taskWithDiffs("task-undo"))))
        val loaded = store.load().tasks.single()

        // Undo nulls completedChanges; that must not be defeated by the preserving write.
        store.save(AgentStoreState(tasks = listOf(loaded.copy(completedChanges = null))))

        assertEquals(emptyMap(), store.loadCompletedDiffs("task-undo"))
        assertNull(store.load().tasks.single().completedChanges)
    }

    @Test
    fun freshlyCapturedDiffsReplaceStoredOnes() = withStore { store ->
        store.save(AgentStoreState(tasks = listOf(taskWithDiffs("task-recapture", text = "first"))))
        val loaded = store.load().tasks.single()

        // A new capture arrives hydrated, so it must overwrite rather than be spliced over.
        val recaptured = taskWithDiffs("task-recapture", text = "second")
        store.save(AgentStoreState(tasks = listOf(loaded.copy(completedChanges = recaptured.completedChanges))))

        val diffs = store.loadCompletedDiffs("task-recapture")
        assertEquals("second", diffs["src/Main.kt"]?.lines?.single()?.text)
    }

    @Test
    fun taskWithoutStoredDiffsLoadsEmpty() = withStore { store ->
        val noChanges = taskWithDiffs("task-plain").copy(completedChanges = null)
        store.save(AgentStoreState(tasks = listOf(noChanges)))
        assertEquals(emptyMap(), store.loadCompletedDiffs("task-plain"))
        assertEquals(emptyMap(), store.loadCompletedDiffs("task-does-not-exist"))
    }

    @Test
    fun deletingATaskRemovesItsRow() = withStore { store ->
        store.save(AgentStoreState(tasks = listOf(taskWithDiffs("task-a"), taskWithDiffs("task-b"))))
        val remaining = store.load().tasks.filter { it.id == "task-a" }
        store.save(AgentStoreState(tasks = remaining))

        assertEquals(listOf("task-a"), store.load().tasks.map { it.id })
        assertEquals(emptyMap(), store.loadCompletedDiffs("task-b"))
    }

    @Test
    fun activeTasksBecomeUnknownOnLoad() = withStore { store ->
        val running = AgentTask(
            id = "task-run",
            title = "still going",
            prompt = "p",
            agent = AgentKind.ClaudeCode,
            cwd = "/tmp",
            originDir = "/tmp",
            status = AgentStatus.Working,
            createdAtMillis = 1,
            startedAtMillis = 10,
        )
        val queued = running.copy(id = "task-q", status = null, startedAtMillis = null)
        store.save(AgentStoreState(tasks = listOf(running, queued)))
        val loaded = store.load()
        assertEquals(setOf(AgentStatus.Error), loaded.tasks.map { it.status }.toSet())
        assertTrue(loaded.tasks.all { it.finishedAtMillis != null })
    }

    @Test
    fun pausedTasksRoundTripThroughStore() = withStore { store ->
        val task = AgentTask(
            id = "task-paused",
            title = "idle chat",
            prompt = "p",
            agent = AgentKind.ClaudeCode,
            cwd = "/tmp",
            originDir = "/tmp",
            status = AgentStatus.Done,
            createdAtMillis = 1,
            startedAtMillis = 10,
            finishedAtMillis = 99,
        )
        store.save(AgentStoreState(tasks = listOf(task)))
        val loaded = store.load()
        assertEquals(listOf(task), loaded.tasks)
    }

    @Test
    fun roundTripsDurableConnectionRecovery() = withStore { store ->
        val task = AgentTask(
            id = "task-recovery",
            title = "wait for CI",
            prompt = "ship it",
            agent = AgentKind.Cursor,
            cwd = "/tmp",
            originDir = "/tmp",
            lane = AgentLaneKind.Acp,
            status = AgentStatus.Done,
            resumable = true,
            connectionRecovery = AgentConnectionRecovery(
                attemptsWithoutProgress = 2,
                reason = AgentConnectionRecoveryReason.Transport,
                nextRetryAtMillis = 3_000,
            ),
            createdAtMillis = 1,
            finishedAtMillis = 2,
        )
        store.save(AgentStoreState(tasks = listOf(task)))
        assertEquals(listOf(task), store.load().tasks)
    }

    @Test
    fun missingFileYieldsDefaults() = withStore { store ->
        val loaded = store.load()
        assertEquals(AgentStoreState(), loaded)
    }

    @Test
    fun roundTripsProviderDefaults() = withStore { store ->
        val defaults = AgentProviderDefaults(
            model = "gpt-5.6-terra",
            reasoningEffort = AgentReasoningEffort.High,
            autonomy = AgentAutonomy.Full,
            sandboxMode = AgentSandboxMode.None,
            planMode = true,
            useWorktree = true,
            attachAndyMcp = true,
            maxBudgetUsd = 4.0,
            lane = AgentLaneKind.Terminal,
        )
        store.save(
            AgentStoreState(
                providerDefaults = mapOf(AgentKind.Codex to defaults),
                lastUsedAgent = AgentKind.Codex,
            ),
        )

        val loaded = store.load()
        assertEquals(mapOf(AgentKind.Codex to defaults), loaded.providerDefaults)
        assertEquals(AgentKind.Codex, loaded.lastUsedAgent)
    }

    @Test
    fun loadsContradictorySandboxDefaultsAsAlignedAutonomy() = withStore { store ->
        val contradictory = AgentProviderDefaults(
            autonomy = AgentAutonomy.ReadOnly,
            sandboxMode = AgentSandboxMode.None,
        )
        store.save(
            AgentStoreState(
                providerDefaults = mapOf(AgentKind.Cursor to contradictory),
                lastUsedAgent = AgentKind.Cursor,
            ),
        )

        val loaded = store.load().providerDefaults.getValue(AgentKind.Cursor)
        assertEquals(AgentAutonomy.Full, loaded.autonomy)
        assertEquals(AgentSandboxMode.None, loaded.sandboxMode)
    }

    @Test
    fun roundTripsLocalRuntimeOnTaskAndDefaults() = withStore { store ->
        val task = AgentTask(
            id = "local-1",
            title = "local llama",
            prompt = "hi",
            agent = AgentKind.Ollama,
            localRuntime = LocalAgentRuntime.Goose,
            model = "ollama/llama3.2",
            createdAtMillis = 1,
        )
        val defaults = AgentProviderDefaults(
            model = "ollama/llama3.2",
            localRuntime = LocalAgentRuntime.Goose,
        )
        store.save(
            AgentStoreState(
                tasks = listOf(task),
                providerDefaults = mapOf(AgentKind.Ollama to defaults),
                lastUsedAgent = AgentKind.Ollama,
            ),
        )
        val loaded = store.load()
        assertEquals(LocalAgentRuntime.Goose, loaded.tasks.single().localRuntime)
        assertEquals(LocalAgentRuntime.Goose, loaded.providerDefaults[AgentKind.Ollama]?.localRuntime)
        assertEquals(AgentKind.Ollama, loaded.lastUsedAgent)
    }

    @Test
    fun persistedLaneWinsWhenAChatHasBothLaneArtifacts() = withStore { store ->
        val task = AgentTask(
            id = "task-handoff",
            title = "handoff",
            prompt = "continue",
            agent = AgentKind.Codex,
            status = AgentStatus.Done,
            lane = AgentLaneKind.Terminal,
            createdAtMillis = 1,
            finishedAtMillis = 2,
        )
        store.taskDir(task.id).mkdirs()
        store.transcriptFile(task.id).writeText("{\"type\":\"user\"}\n")
        store.scrollbackFile(task.id).writeText("\u001b[0m>")
        store.save(AgentStoreState(tasks = listOf(task)))

        assertEquals(AgentLaneKind.Terminal, store.load().tasks.single().lane)
    }

    @Test
    fun roundTripsTypedProjectWorkflows() = withStore { store ->
        val specProfile = ProjectAgentProfile(
            agent = AgentKind.Codex,
            model = "gpt-5.6-sol",
            reasoningEffort = AgentReasoningEffort.ExtraHigh,
            fastMode = true,
            autonomy = AgentAutonomy.ReadOnly,
            sandboxMode = AgentSandboxMode.ReadOnly,
            maxBudgetUsd = 1.25,
        )
        val buildProfile = ProjectAgentProfile(
            agent = AgentKind.ClaudeCode,
            model = "sonnet",
            reasoningEffort = AgentReasoningEffort.Medium,
            useWorktree = true,
            attachAndyMcp = true,
        )
        val verifyProfile = ProjectAgentProfile(
            agent = AgentKind.Codex,
            model = "gpt-5.6-terra",
            reasoningEffort = AgentReasoningEffort.High,
            sandboxMode = AgentSandboxMode.ReadOnly,
        )
        val reviewProfile = ProjectAgentProfile(
            agent = AgentKind.Codex,
            model = "gpt-5.6-orbit",
            reasoningEffort = AgentReasoningEffort.High,
            autonomy = AgentAutonomy.Standard,
            sandboxMode = AgentSandboxMode.WorkspaceWrite,
            attachAndyMcp = true,
        )
        val plan = ProjectPlanVersion(1, "1. Add workflow state\n2. Verify it", "run-spec-1", 100)
        val buildAttempt = ProjectTaskAttempt(
            runId = "run-build-1",
            stage = ProjectWorkflowStage.Build,
            attempt = 1,
            prompt = "frozen build prompt",
            profile = buildProfile,
            scratchpadSnapshot = "do not change the API",
            createdAtMillis = 200,
        )
        val verifyAttempt = ProjectTaskAttempt(
            runId = "run-verify-1",
            stage = ProjectWorkflowStage.Verification,
            attempt = 1,
            prompt = "verification prompt",
            profile = verifyProfile,
            createdAtMillis = 300,
            reviewedBuildRunId = "run-build-1",
            reviewGeneration = 3,
        )
        val reviewAttempt = ProjectTaskAttempt(
            runId = "run-review-1",
            stage = ProjectWorkflowStage.Review,
            attempt = 1,
            prompt = "review prompt",
            profile = reviewProfile,
            scratchpadSnapshot = "review context",
            createdAtMillis = 260,
            reviewedBuildRunId = "run-build-1",
            reviewGeneration = 3,
        )
        val spec = ProjectTask(
            id = "spec-1", projectId = "project-1", kind = ProjectTaskKind.Spec,
            title = "Plan workflows", instructions = "Design the workflow", profile = specProfile,
            includeScratchpad = true, imagePaths = listOf("/tmp/mockup.png", "/tmp/wireframe.jpg"),
            state = ProjectTaskState.Completed, planVersions = listOf(plan),
            grillMeEnabled = true, attempts = listOf(ProjectTaskAttempt("run-spec-1", ProjectWorkflowStage.Spec, 1, "spec prompt", specProfile, "scratch", 90)),
            createdAtMillis = 80, updatedAtMillis = 100,
        )
        val build = ProjectTask(
            id = "build-1", projectId = "project-1", kind = ProjectTaskKind.Build,
            title = "Build workflows", instructions = "Keep compatibility", profile = buildProfile,
            includeScratchpad = false, state = ProjectTaskState.Waiting, linkedSpecTaskId = spec.id,
            linkedReviewTaskId = "review-1",
            linkedVerificationTaskId = "verify-1",
            planSnapshot = ProjectPlanSnapshot(plan.text, spec.id, 1, "Plan workflows · v1"),
            buildNotes = "Keep compatibility", verificationInstructions = "Run desktop tests",
            reviewEnabled = true, reviewInstructions = "Focus on security", reviewGeneration = 3,
            maxReviewFailures = 5, reviewReopenedCompleted = true,
            maxVerificationAttempts = 4, maxBudgetUsd = 3.5, paused = true,
            workspacePath = "/tmp/worktree", worktreePath = "/tmp/worktree",
            branchName = "codex/workflow", worktreeOwnerRunId = "run-build-1", attempts = listOf(buildAttempt),
            lastError = "waiting for a retry",
            createdAtMillis = 150, updatedAtMillis = 250,
        )
        val review = ProjectTask(
            id = "review-1", projectId = "project-1", kind = ProjectTaskKind.Review,
            title = "Review workflows", instructions = "Focus on security", profile = reviewProfile,
            includeScratchpad = true, state = ProjectTaskState.Failed, linkedSpecTaskId = spec.id,
            linkedBuildTaskId = build.id, linkedVerificationTaskId = "verify-1", planSnapshot = build.planSnapshot,
            reviewEnabled = true, reviewInstructions = "Focus on security", reviewGeneration = 3,
            attempts = listOf(reviewAttempt),
            reviewVerdicts = listOf(
                ProjectReviewVerdict(
                    status = ProjectReviewStatus.ChangesRequested,
                    summary = "One blocker remains",
                    findings = listOf(
                        ProjectReviewFinding(
                            ProjectReviewFindingSeverity.Blocking,
                            "Unsafe fallback",
                            "Validation can be skipped",
                            "src/Main.kt",
                            42,
                        ),
                    ),
                    runId = "run-review-1",
                    reviewedBuildRunId = "run-build-1",
                    reviewGeneration = 3,
                    createdAtMillis = 280,
                ),
            ),
            createdAtMillis = 150, updatedAtMillis = 280,
        )
        val verification = ProjectTask(
            id = "verify-1", projectId = "project-1", kind = ProjectTaskKind.Verification,
            title = "Verify workflows", instructions = "Run desktop tests", profile = verifyProfile,
            includeScratchpad = false, state = ProjectTaskState.Failed, linkedSpecTaskId = spec.id, linkedBuildTaskId = build.id,
            planSnapshot = build.planSnapshot,
            verificationInstructions = "Run desktop tests", attempts = listOf(verifyAttempt),
            verdicts = listOf(ProjectVerificationVerdict(ProjectVerificationStatus.Failed, "One test failed", listOf("compile passed"), listOf("desktopTest failed"), "run-verify-1", 350, "run-build-1", 3)),
            createdAtMillis = 150, updatedAtMillis = 350,
        )
        val workflow = ProjectWorkflowState(
            projectId = "project-1",
            scratchpad = "persistent project context",
            profiles = mapOf(ProjectTaskKind.Spec to specProfile, ProjectTaskKind.Build to buildProfile, ProjectTaskKind.Review to reviewProfile, ProjectTaskKind.Verification to verifyProfile),
            tasks = listOf(spec, build, review, verification),
            legacyNotesMigrated = true,
        )

        store.save(AgentStoreState(projectWorkflows = mapOf(workflow.projectId to workflow)))

        assertEquals(mapOf(workflow.projectId to workflow), store.load().projectWorkflows)
    }

    @Test
    fun roundTripsWorkflowWithoutReviewTask() = withStore { store ->
        val profile = ProjectAgentProfile()
        val build = ProjectTask(
            id = "build-v2", projectId = "project-v2", kind = ProjectTaskKind.Build,
            title = "Legacy typed build", instructions = "", profile = profile, includeScratchpad = false,
            linkedVerificationTaskId = "verify-v2", planSnapshot = ProjectPlanSnapshot("Frozen v2 plan"),
            verificationInstructions = "Run checks", createdAtMillis = 1, updatedAtMillis = 2,
        )
        val verify = ProjectTask(
            id = "verify-v2", projectId = "project-v2", kind = ProjectTaskKind.Verification,
            title = "Verify legacy build", instructions = "Run checks", profile = profile, includeScratchpad = false,
            linkedBuildTaskId = build.id, verificationInstructions = "Run checks", createdAtMillis = 1, updatedAtMillis = 2,
        )
        val workflow = ProjectWorkflowState("project-v2", tasks = listOf(build, verify))
        store.save(AgentStoreState(projectWorkflows = mapOf(workflow.projectId to workflow)))

        val loaded = store.load().projectWorkflows.getValue("project-v2")
        assertEquals(false, loaded.tasks.first { it.kind == ProjectTaskKind.Build }.reviewEnabled)
        assertEquals(emptyList(), loaded.tasks.filter { it.kind == ProjectTaskKind.Review })
        assertEquals(listOf("build-v2", "verify-v2"), loaded.tasks.map { it.id })
    }

    @Test
    fun roundTripsArchivedFlag() = withStore { store ->
        val task = AgentTask(
            id = "archived-task",
            title = "old chat",
            prompt = "done",
            agent = AgentKind.Codex,
            projectId = "proj-1",
            status = AgentStatus.Done,
            createdAtMillis = 42,
            archived = true,
        )
        store.save(AgentStoreState(tasks = listOf(task)))
        assertEquals(true, store.load().tasks.single().archived)
    }

    @Test
    fun roundTripsTranscriptCompressedFlag() = withStore { store ->
        val task = AgentTask(
            id = "compressed-task",
            title = "compressed chat",
            prompt = "done",
            agent = AgentKind.Codex,
            status = AgentStatus.Done,
            createdAtMillis = 42,
            archived = true,
            transcriptCompressed = true,
        )
        store.save(AgentStoreState(tasks = listOf(task)))
        assertEquals(true, store.load().tasks.single().transcriptCompressed)
    }

    @Test
    fun refusesEmptySaveOverPopulatedStore() = withStore { store ->
        val task = AgentTask(
            id = "keep-me",
            title = "important",
            prompt = "p",
            agent = AgentKind.Codex,
            status = AgentStatus.Done,
            createdAtMillis = 1,
        )
        store.save(AgentStoreState(tasks = listOf(task)))
        store.save(AgentStoreState())
        assertEquals(listOf(task.id), store.load().tasks.map { it.id })
    }

    @Test
    fun allowsEmptySaveWhenExplicit() = withStore { store ->
        val task = AgentTask(
            id = "delete-me",
            title = "gone",
            prompt = "p",
            agent = AgentKind.Codex,
            status = AgentStatus.Done,
            createdAtMillis = 1,
        )
        store.save(AgentStoreState(tasks = listOf(task)))
        store.save(AgentStoreState(), allowEmptyTaskList = true)
        assertTrue(store.load().tasks.isEmpty())
    }

    @Test
    fun migratesLegacyTomlOnFirstLoad() {
        val dir = File.createTempFile("andy-agents-migrate", null).also {
            it.delete()
            it.mkdirs()
        }
        try {
            val db = File(dir, "agents.db")
            val toml = File(dir, "agents.toml")
            toml.writeText(
                """
                version = 4
                maxConcurrent = 8
                lastUsedAgent = "Codex"

                [[tasks]]
                id = "legacy-task"
                title = "legacy chat"
                prompt = "hello"
                agent = "Codex"
                status = "Done"
                createdAtMillis = 42
                """.trimIndent() + "\n",
            )
            val store = DesktopAgentTaskStore(db)
            val loaded = runBlocking { store.load() }
            assertEquals(listOf("legacy-task"), loaded.tasks.map { it.id })
            assertTrue(!toml.exists(), "legacy toml should be archived after migration")
            assertTrue(File(dir, "agents.toml.migrated").isFile)
            val reload = runBlocking { store.load() }
            assertEquals(listOf("legacy-task"), reload.tasks.map { it.id })
        } finally {
            dir.deleteRecursively()
        }
    }
}
