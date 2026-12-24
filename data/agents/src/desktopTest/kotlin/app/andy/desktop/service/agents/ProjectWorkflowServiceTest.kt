package app.andy.desktop.service.agents

import app.andy.model.ActionProject
import app.andy.model.ActionsConfig
import app.andy.model.AgentAutonomy
import app.andy.model.AgentEvent
import app.andy.model.AgentKind
import app.andy.model.AgentLaneKind
import app.andy.model.AgentSandboxMode
import app.andy.model.AgentTask
import app.andy.model.AgentStatus
import app.andy.model.AgentUserInputOrigin
import app.andy.model.AgentUserInputQuestion
import app.andy.model.AgentUserInputRequest
import app.andy.model.ProjectAgentProfile
import app.andy.model.ProjectBuildPairDraft
import app.andy.model.ProjectNote
import app.andy.model.ProjectPlanSnapshot
import app.andy.model.ProjectPlanVersion
import app.andy.model.ProjectReviewFindingSeverity
import app.andy.model.ProjectReviewStatus
import app.andy.model.ProjectSpecDraft
import app.andy.model.ProjectTaskKind
import app.andy.model.ProjectTaskState
import app.andy.model.ProjectVerificationStatus
import app.andy.model.ProjectWorkflowStage
import app.andy.model.WorkspaceState
import app.andy.service.ActionConfigStore
import app.andy.service.CommandResult
import app.andy.service.McpServerService
import app.andy.service.WorkspaceStore
import java.io.File
import java.util.Collections
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import app.andy.desktop.test.OptInGates.harnessTimeoutMillis

class ProjectWorkflowServiceTest {
    @Test
    fun manualCompleteBuildAttemptAdvancesWorkflow() = runBlocking {
        withHarness(
            WorkflowAdapter(
                // Hold until completeWorkflowRun force-kills the shell. A short sleep races
                // under loaded macOS CI where start/observe can take longer than 20s.
                buildKeepAliveSeconds = (harnessTimeoutMillis(60_000, 180_000, 300_000) / 1_000L).toInt(),
                reviewOutcomes = ArrayDeque(listOf("approved")),
            ),
        ) { harness ->
            val buildId = saveExternalPair(harness.service, reviewEnabled = true)
            harness.service.startBuildPair(buildId)
            val buildRun = awaitValue {
                harness.service.tasks.value.firstOrNull {
                    it.workflowStage == ProjectWorkflowStage.Build && it.isActive
                }
            }
            harness.service.completeWorkflowRun(buildRun.id)
            await {
                harness.service.tasks.value.first { it.id == buildRun.id }.status == AgentStatus.Done
            }
            await {
                harness.service.tasks.value.any { it.workflowStage == ProjectWorkflowStage.Review }
            }
            await {
                harness.service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == buildId }?.state ==
                    ProjectTaskState.Completed
            }
            val workflow = harness.service.projects.value.getValue("project-1")
            val build = workflow.tasks.first { it.id == buildId }
            val review = workflow.tasks.first { it.id == build.linkedReviewTaskId }
            assertEquals(1, review.attempts.size)
            assertEquals(ProjectReviewStatus.Approved, review.reviewVerdicts.single().status)
        }
    }

    @Test
    fun recoveryFollowUpsWaitForOneManualCumulativeReview() = runBlocking {
        withHarness(WorkflowAdapter(reviewOutcomes = ArrayDeque(listOf("approved", "approved")))) { harness ->
            val buildId = saveExternalPair(harness.service, reviewEnabled = true)
            harness.service.startBuildPair(buildId)
            await {
                harness.service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == buildId }?.state == ProjectTaskState.Completed
            }

            harness.service.startRecoveryFollowUp(buildId, "The confirmation toast never appears after rotation.")
            await {
                harness.service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == buildId }?.state == ProjectTaskState.Paused
            }
            var workflow = harness.service.projects.value.getValue("project-1")
            var build = workflow.tasks.first { it.id == buildId }
            assertTrue(build.recoveryMode)
            assertTrue(build.reviewStale)
            assertEquals(2, build.attempts.size)
            assertTrue(build.attempts.last().isRecoveryFollowUp)
            assertTrue(build.attempts.last().prompt.contains("confirmation toast"))
            val originalWorkspace = harness.service.tasks.value.first { it.id == build.attempts.first().runId }.cwd
            val recoveryWorkspace = harness.service.tasks.value.first { it.id == build.attempts.last().runId }.cwd
            assertEquals(originalWorkspace, recoveryWorkspace, "recovery follow-ups must reuse the workflow workspace")
            assertEquals(1, workflow.tasks.first { it.id == build.linkedReviewTaskId }.attempts.size, "review must not start automatically")
            assertEquals(1, workflow.tasks.first { it.id == build.linkedVerificationTaskId }.attempts.size, "verification stays historical")

            harness.service.startRecoveryReview(buildId)
            await {
                harness.service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == buildId }?.state == ProjectTaskState.Completed
            }
            workflow = harness.service.projects.value.getValue("project-1")
            build = workflow.tasks.first { it.id == buildId }
            val review = workflow.tasks.first { it.id == build.linkedReviewTaskId }
            assertFalse(build.recoveryMode)
            assertFalse(build.reviewStale)
            assertEquals(2, review.attempts.size)
            assertTrue(review.attempts.last().isRecoveryFollowUp)
            assertTrue(review.attempts.last().prompt.contains("cumulative re-review"))
            assertEquals(1, workflow.tasks.first { it.id == build.linkedVerificationTaskId }.attempts.size, "manual approval completes without verification")
        }
    }

    @Test
    fun recoveryReviewRejectionReturnsToManualFixModeWithoutAutoBuild() = runBlocking {
        withHarness(WorkflowAdapter(reviewOutcomes = ArrayDeque(listOf("approved", "changes", "approved")))) { harness ->
            val buildId = saveExternalPair(harness.service, reviewEnabled = true)
            harness.service.startBuildPair(buildId)
            await {
                harness.service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == buildId }?.state == ProjectTaskState.Completed
            }

            harness.service.startRecoveryFollowUp(buildId, "Fix the validation message.")
            await { harness.service.projects.value["project-1"]?.tasks?.first { it.id == buildId }?.state == ProjectTaskState.Paused }
            harness.service.startRecoveryReview(buildId)
            await {
                val workflow = harness.service.projects.value["project-1"] ?: return@await false
                workflow.tasks.first { it.id == buildId }.state == ProjectTaskState.Paused &&
                    workflow.tasks.first { it.id == workflow.tasks.first { task -> task.id == buildId }.linkedReviewTaskId }.reviewVerdicts.size == 2
            }
            var build = harness.service.projects.value.getValue("project-1").tasks.first { it.id == buildId }
            assertTrue(build.recoveryMode)
            assertTrue(build.reviewStale)
            assertEquals(2, build.attempts.size, "rejected recovery review must not launch another build")

            harness.service.startRecoveryFollowUp(buildId, "Also cover the whitespace path.")
            await { harness.service.projects.value["project-1"]?.tasks?.first { it.id == buildId }?.state == ProjectTaskState.Paused }
            harness.service.startRecoveryReview(buildId)
            await { harness.service.projects.value["project-1"]?.tasks?.first { it.id == buildId }?.state == ProjectTaskState.Completed }
            build = harness.service.projects.value.getValue("project-1").tasks.first { it.id == buildId }
            assertEquals(3, build.attempts.size)
            assertFalse(build.recoveryMode)
        }
    }

    @Test
    fun recoveryReviewAllowsMultipleReviewsUnderSingleReviewPassAndPausedBuild() = runBlocking {
        withHarness(WorkflowAdapter(reviewOutcomes = ArrayDeque(listOf("changes", "changes", "approved")))) { harness ->
            val buildId = harness.service.saveBuildPair(
                ProjectBuildPairDraft(
                    projectId = "project-1",
                    title = "Implement external plan",
                    plan = ProjectPlanSnapshot("1. Add the feature\n2. Test it"),
                    buildNotes = "",
                    verificationInstructions = "Run deterministic checks",
                    buildProfile = buildProfile(useWorktree = false),
                    verificationProfile = verifyProfile(),
                    reviewEnabled = true,
                    singleReviewPass = true,
                    reviewInstructions = "Flag regressions",
                    reviewProfile = reviewProfile(),
                ),
            )
            harness.service.startBuildPair(buildId)
            await {
                harness.service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == buildId }?.state ==
                    ProjectTaskState.NeedsAttention
            }
            var build = harness.service.projects.value.getValue("project-1").tasks.first { it.id == buildId }
            assertTrue(build.paused)

            // First manual recovery follow-up + review (which requests changes again)
            harness.service.startRecoveryFollowUp(buildId, "Fix review findings.")
            await { harness.service.projects.value["project-1"]?.tasks?.first { it.id == buildId }?.state == ProjectTaskState.Paused }
            val error1 = harness.service.startRecoveryReview(buildId)
            assertEquals(null, error1)
            await {
                val workflow = harness.service.projects.value["project-1"] ?: return@await false
                workflow.tasks.first { it.id == buildId }.state == ProjectTaskState.Paused &&
                    workflow.tasks.first { it.id == workflow.tasks.first { task -> task.id == buildId }.linkedReviewTaskId }.reviewVerdicts.size == 2
            }
            build = harness.service.projects.value.getValue("project-1").tasks.first { it.id == buildId }
            assertTrue(build.recoveryMode)
            assertTrue(build.reviewStale)

            // Second manual recovery follow-up + review (must succeed despite singleReviewPass and prior failure in generation)
            harness.service.startRecoveryFollowUp(buildId, "Fix secondary findings.")
            await { harness.service.projects.value["project-1"]?.tasks?.first { it.id == buildId }?.state == ProjectTaskState.Paused }
            val error2 = harness.service.startRecoveryReview(buildId)
            assertEquals(null, error2, "single review pass must not block manual recovery review")
            await { harness.service.projects.value["project-1"]?.tasks?.first { it.id == buildId }?.state == ProjectTaskState.Completed }
            build = harness.service.projects.value.getValue("project-1").tasks.first { it.id == buildId }
            assertEquals(3, build.attempts.size)
            assertFalse(build.recoveryMode)
            assertFalse(build.paused)
        }
    }

    @Test
    fun reviewApprovalBlocksVerificationAndIsStampedToTheExactBuild() = runBlocking {
        withHarness(WorkflowAdapter(reviewOutcomes = ArrayDeque(listOf("approved-warnings")))) { harness ->
            val buildId = saveExternalPair(harness.service, reviewEnabled = true)
            harness.service.startBuildPair(buildId)
            await {
                harness.service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == buildId }?.state == ProjectTaskState.Completed
            }
            val workflow = harness.service.projects.value.getValue("project-1")
            val build = workflow.tasks.first { it.id == buildId }
            val review = workflow.tasks.first { it.id == build.linkedReviewTaskId }
            val verification = workflow.tasks.first { it.id == build.linkedVerificationTaskId }
            val buildRunId = build.attempts.single().runId
            assertEquals(listOf(ProjectWorkflowStage.Build, ProjectWorkflowStage.Review, ProjectWorkflowStage.Verification), harness.service.tasks.value.mapNotNull { it.workflowStage })
            assertEquals(ProjectReviewStatus.Approved, review.reviewVerdicts.single().status)
            assertEquals(listOf(ProjectReviewFindingSeverity.Warning, ProjectReviewFindingSeverity.Nit), review.reviewVerdicts.single().findings.map { it.severity })
            assertEquals(buildRunId, review.attempts.single().reviewedBuildRunId)
            assertEquals(buildRunId, review.reviewVerdicts.single().reviewedBuildRunId)
            assertEquals(buildRunId, verification.attempts.single().reviewedBuildRunId)
            assertEquals(build.reviewGeneration, verification.verdicts.single().reviewGeneration)
            assertTrue(harness.service.tasks.value.first { it.workflowStage == ProjectWorkflowStage.Review }.prompt.contains("Standard review rubric"))
        }
    }

    @Test
    fun blockingReviewRebuildsAndFreshApprovalIsRequiredBeforeVerification() = runBlocking {
        withHarness(WorkflowAdapter(reviewOutcomes = ArrayDeque(listOf("changes", "approved")))) { harness ->
            val buildId = saveExternalPair(harness.service, reviewEnabled = true)
            harness.service.startBuildPair(buildId)
            await {
                harness.service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == buildId }?.state == ProjectTaskState.Completed
            }
            val workflow = harness.service.projects.value.getValue("project-1")
            val build = workflow.tasks.first { it.id == buildId }
            val review = workflow.tasks.first { it.id == build.linkedReviewTaskId }
            val verification = workflow.tasks.first { it.id == build.linkedVerificationTaskId }
            assertEquals(2, build.attempts.size)
            assertEquals(listOf(ProjectReviewStatus.ChangesRequested, ProjectReviewStatus.Approved), review.reviewVerdicts.map { it.status })
            assertEquals(1, verification.attempts.size)
            assertNotEquals(review.reviewVerdicts.first().reviewedBuildRunId, review.reviewVerdicts.last().reviewedBuildRunId)
            val retryRun = harness.service.tasks.value.first { it.id == build.attempts.last().runId }
            assertTrue(retryRun.prompt.contains("Unsafe fallback"))
        }
    }

    @Test
    fun verificationFailureInvalidatesReviewAndRunsItAgainAfterTheRebuild() = runBlocking {
        withHarness(
            WorkflowAdapter(
                reviewOutcomes = ArrayDeque(listOf("approved", "approved")),
                verificationOutcomes = ArrayDeque(listOf("failed", "passed")),
            ),
        ) { harness ->
            val buildId = saveExternalPair(harness.service, reviewEnabled = true)
            harness.service.startBuildPair(buildId)
            await {
                harness.service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == buildId }?.state == ProjectTaskState.Completed
            }
            val workflow = harness.service.projects.value.getValue("project-1")
            val build = workflow.tasks.first { it.id == buildId }
            val review = workflow.tasks.first { it.id == build.linkedReviewTaskId }
            val verification = workflow.tasks.first { it.id == build.linkedVerificationTaskId }
            assertEquals(2, build.attempts.size)
            assertEquals(2, review.attempts.size)
            assertEquals(2, verification.attempts.size)
            assertEquals(build.attempts.map { it.runId }, review.reviewVerdicts.map { it.reviewedBuildRunId })
        }
    }

    @Test
    fun malformedReviewNeedsAttentionWithoutConsumingTheFailureLimit() = runBlocking {
        withHarness(WorkflowAdapter(reviewOutcomes = ArrayDeque(listOf("malformed", "approved")))) { harness ->
            val buildId = saveExternalPair(harness.service, reviewEnabled = true)
            harness.service.startBuildPair(buildId)
            await { harness.service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == buildId }?.state == ProjectTaskState.NeedsAttention }
            var workflow = harness.service.projects.value.getValue("project-1")
            var build = workflow.tasks.first { it.id == buildId }
            var review = workflow.tasks.first { it.id == build.linkedReviewTaskId }
            assertTrue(review.reviewVerdicts.isEmpty())
            assertEquals(1, build.attempts.size)

            harness.service.resumeBuildPair(buildId)
            await { harness.service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == buildId }?.state == ProjectTaskState.Completed }
            workflow = harness.service.projects.value.getValue("project-1")
            build = workflow.tasks.first { it.id == buildId }
            review = workflow.tasks.first { it.id == build.linkedReviewTaskId }
            assertEquals(1, build.attempts.size, "malformed Review output must not trigger another Build")
            assertEquals(2, review.attempts.size)
            assertEquals(1, review.reviewVerdicts.size)
        }
    }

    @Test
    fun lateReviewArtifactRecoveredOnResumeWithoutStartingAnotherReview() = runBlocking {
        withHarness(WorkflowAdapter(reviewOutcomes = ArrayDeque(listOf("malformed")))) { harness ->
            val buildId = saveExternalPair(harness.service, reviewEnabled = true)
            harness.service.startBuildPair(buildId)
            await {
                harness.service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == buildId }?.state ==
                    ProjectTaskState.NeedsAttention
            }
            val workflow = harness.service.projects.value.getValue("project-1")
            val build = workflow.tasks.first { it.id == buildId }
            val review = workflow.tasks.first { it.id == build.linkedReviewTaskId }
            val reviewRunId = review.attempts.single().runId
            val reviewRun = harness.service.tasks.value.first { it.id == reviewRunId }
            File(AgentWorkflowArtifacts.dirFor(File(harness.projectDir.absolutePath), reviewRun.id), "review.json")
                .writeText("""{"status":"approved","summary":"Late artifact","findings":[]}""")

            harness.service.resumeBuildPair(buildId)
            await {
                harness.service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == buildId }?.state ==
                    ProjectTaskState.Completed
            }
            val recovered = harness.service.projects.value.getValue("project-1")
            val recoveredReview = recovered.tasks.first { it.id == build.linkedReviewTaskId }
            assertEquals(1, recoveredReview.attempts.size)
            assertEquals(ProjectReviewStatus.Approved, recoveredReview.reviewVerdicts.single().status)
        }
    }

    @Test
    fun duplicateTerminalReviewBlockAdvancesThePair() = runBlocking {
        withHarness(WorkflowAdapter(reviewOutcomes = ArrayDeque(listOf("duplicate-leading")))) { harness ->
            val buildId = saveExternalPair(harness.service, reviewEnabled = true)
            harness.service.startBuildPair(buildId)
            await { harness.service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == buildId }?.state == ProjectTaskState.Completed }
            val workflow = harness.service.projects.value.getValue("project-1")
            val build = workflow.tasks.first { it.id == buildId }
            val review = workflow.tasks.first { it.id == build.linkedReviewTaskId }
            assertEquals(ProjectReviewStatus.Approved, review.reviewVerdicts.single().status)
            assertEquals("Approved", review.reviewVerdicts.single().summary)
        }
    }

    @Test
    fun invalidReviewContractsNeverAdvanceOrConsumeAReviewFailure() = runBlocking {
        listOf("malformed", "contradictory", "trailing").forEach { outcome ->
            withHarness(WorkflowAdapter(reviewOutcomes = ArrayDeque(listOf(outcome)))) { harness ->
                val buildId = saveExternalPair(harness.service, reviewEnabled = true)
                harness.service.startBuildPair(buildId)
                await { harness.service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == buildId }?.state == ProjectTaskState.NeedsAttention }
                val workflow = harness.service.projects.value.getValue("project-1")
                val build = workflow.tasks.first { it.id == buildId }
                val review = workflow.tasks.first { it.id == build.linkedReviewTaskId }
                val verification = workflow.tasks.first { it.id == build.linkedVerificationTaskId }
                assertEquals(1, review.attempts.size, outcome)
                assertTrue(review.reviewVerdicts.isEmpty(), outcome)
                assertTrue(verification.attempts.isEmpty(), outcome)
            }
        }
    }

    @Ignore("Reported cost is no longer injected via headless TaskResult events")
    @Test
    fun reviewCostAndScratchpadJoinThePairGuardrail() = runBlocking {
        withHarness(WorkflowAdapter(reportedCostUsd = 0.3)) { harness ->
            harness.service.updateScratchpad("project-1", "Audit the trust boundary")
            val buildId = harness.service.saveBuildPair(
                ProjectBuildPairDraft(
                    projectId = "project-1",
                    title = "Guarded review",
                    plan = ProjectPlanSnapshot("Implement guarded review"),
                    buildNotes = "",
                    verificationInstructions = "Run focused checks",
                    buildProfile = buildProfile(false),
                    verificationProfile = verifyProfile(),
                    maxBudgetUsd = 0.5,
                    reviewEnabled = true,
                    reviewProfile = reviewProfile(),
                    includeScratchpadInReview = true,
                ),
            )
            harness.service.startBuildPair(buildId)
            await { harness.service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == buildId }?.state == ProjectTaskState.NeedsAttention }
            val workflow = harness.service.projects.value.getValue("project-1")
            val build = workflow.tasks.first { it.id == buildId }
            val review = workflow.tasks.first { it.id == build.linkedReviewTaskId }
            val verification = workflow.tasks.first { it.id == build.linkedVerificationTaskId }
            assertEquals("Audit the trust boundary", review.attempts.single().scratchpadSnapshot)
            assertTrue(review.attempts.single().prompt.contains("Audit the trust boundary"))
            assertEquals(ProjectReviewStatus.Approved, review.reviewVerdicts.single().status)
            assertTrue(verification.attempts.isEmpty())
            assertTrue(build.lastError?.contains("cost") == true)
        }
    }

    @Test
    fun singleReviewPassStopsAfterOneBlockingReview() = runBlocking {
        withHarness(WorkflowAdapter(reviewOutcomes = ArrayDeque(listOf("changes", "changes")))) { harness ->
            val buildId = harness.service.saveBuildPair(
                ProjectBuildPairDraft(
                    projectId = "project-1",
                    title = "Implement external plan",
                    plan = ProjectPlanSnapshot("1. Add the feature\n2. Test it"),
                    buildNotes = "",
                    verificationInstructions = "Run deterministic checks",
                    buildProfile = buildProfile(useWorktree = false),
                    verificationProfile = verifyProfile(),
                    reviewEnabled = true,
                    singleReviewPass = true,
                    reviewInstructions = "Flag correctness, security, and scope regressions",
                    reviewProfile = reviewProfile(),
                ),
            )
            harness.service.startBuildPair(buildId)
            await { harness.service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == buildId }?.state == ProjectTaskState.NeedsAttention }
            val workflow = harness.service.projects.value.getValue("project-1")
            val build = workflow.tasks.first { it.id == buildId }
            val review = workflow.tasks.first { it.id == build.linkedReviewTaskId }
            val verification = workflow.tasks.first { it.id == build.linkedVerificationTaskId }
            assertEquals(1, build.attempts.size)
            assertEquals(1, review.reviewVerdicts.count { it.status == ProjectReviewStatus.ChangesRequested })
            assertTrue(build.lastError?.contains("single review pass") == true)
            assertTrue(verification.attempts.isEmpty())
        }
    }

    @Test
    fun fifthBlockingReviewStopsWithoutLaunchingVerification() = runBlocking {
        withHarness(WorkflowAdapter(reviewOutcomes = ArrayDeque(List(5) { "changes" }))) { harness ->
            val buildId = saveExternalPair(harness.service, reviewEnabled = true)
            harness.service.startBuildPair(buildId)
            await { harness.service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == buildId }?.state == ProjectTaskState.NeedsAttention }
            val workflow = harness.service.projects.value.getValue("project-1")
            val build = workflow.tasks.first { it.id == buildId }
            val review = workflow.tasks.first { it.id == build.linkedReviewTaskId }
            val verification = workflow.tasks.first { it.id == build.linkedVerificationTaskId }
            assertEquals(5, build.attempts.size)
            assertEquals(5, review.reviewVerdicts.count { it.status == ProjectReviewStatus.ChangesRequested })
            assertTrue(verification.attempts.isEmpty())
        }
    }

    @Test
    fun recoveryFollowUpEscapesNeedsAttentionAfterReviewLimit() = runBlocking {
        withHarness(WorkflowAdapter(reviewOutcomes = ArrayDeque(List(5) { "changes" }))) { harness ->
            val buildId = saveExternalPair(harness.service, reviewEnabled = true)
            harness.service.startBuildPair(buildId)
            await {
                harness.service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == buildId }?.state ==
                    ProjectTaskState.NeedsAttention
            }

            val error = harness.service.startRecoveryFollowUp(
                buildId,
                "I fixed the validation fallback locally; please re-apply cleanly.",
            )
            assertEquals(null, error, "attention after the review limit must allow recovery follow-ups")
            await {
                harness.service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == buildId }?.let {
                    it.state == ProjectTaskState.Paused && it.recoveryMode
                } == true
            }
            val build = harness.service.projects.value.getValue("project-1").tasks.first { it.id == buildId }
            assertEquals(6, build.attempts.size)
            assertTrue(build.attempts.last().isRecoveryFollowUp)
            assertEquals(2, build.reviewGeneration, "recovery must open a fresh review generation past the 5/5 gate")
            assertEquals(null, build.lastError)
        }
    }

    @Test
    fun enablingCompletedWorkflowWaitsForResumeAndRedisablingRestoresCompletion() = runBlocking {
        withHarness(WorkflowAdapter()) { harness ->
            val buildId = saveExternalPair(harness.service)
            harness.service.startBuildPair(buildId)
            await { harness.service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == buildId }?.state == ProjectTaskState.Completed }
            val completedRunCount = harness.service.tasks.value.size

            editReviewSetting(harness.service, buildId, enabled = true)
            var workflow = harness.service.projects.value.getValue("project-1")
            var build = workflow.tasks.first { it.id == buildId }
            assertEquals(ProjectTaskState.Paused, build.state)
            assertEquals(1, build.reviewGeneration)
            assertEquals(completedRunCount, harness.service.tasks.value.size, "saving an enabled Review must not spend automatically")

            editReviewSetting(harness.service, buildId, enabled = false)
            workflow = harness.service.projects.value.getValue("project-1")
            build = workflow.tasks.first { it.id == buildId }
            assertEquals(ProjectTaskState.Completed, build.state)
            assertTrue(workflow.tasks.none { it.kind == ProjectTaskKind.Review }, "a never-run Review does not need a disabled audit row")
            assertEquals(completedRunCount, harness.service.tasks.value.size)

            editReviewSetting(harness.service, buildId, enabled = true)
            workflow = harness.service.projects.value.getValue("project-1")
            build = workflow.tasks.first { it.id == buildId }
            assertEquals(2, build.reviewGeneration, "re-enabling must always create a fresh generation")
            harness.service.resumeBuildPair(buildId)
            await { harness.service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == buildId }?.state == ProjectTaskState.Completed }
            workflow = harness.service.projects.value.getValue("project-1")
            build = workflow.tasks.first { it.id == buildId }
            val review = workflow.tasks.first { it.id == build.linkedReviewTaskId }
            val verify = workflow.tasks.first { it.id == build.linkedVerificationTaskId }
            assertEquals(1, build.attempts.size)
            assertEquals(1, review.attempts.size)
            assertEquals(2, verify.attempts.size, "reopened completion requires a fresh Verification")
        }
    }

    @Test
    fun disablingReviewWithHistoryKeepsADisabledAuditRow() = runBlocking {
        withHarness(WorkflowAdapter()) { harness ->
            val buildId = saveExternalPair(harness.service, reviewEnabled = true)
            harness.service.startBuildPair(buildId)
            await { harness.service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == buildId }?.state == ProjectTaskState.Completed }
            editReviewSetting(harness.service, buildId, enabled = false)

            val workflow = harness.service.projects.value.getValue("project-1")
            val build = workflow.tasks.first { it.id == buildId }
            val review = workflow.tasks.first { it.id == build.linkedReviewTaskId }
            assertFalse(build.reviewEnabled)
            assertEquals(ProjectTaskState.Disabled, review.state)
            assertEquals(1, review.reviewVerdicts.size)
        }
    }

    @Test
    fun writeEnabledReviewChangesAreVisibleToVerificationInTheSharedWorkspace() = runBlocking {
        if (System.getProperty("os.name").contains("windows", ignoreCase = true)) return@runBlocking
        withHarness(WorkflowAdapter(reviewWritesFile = true), gitRepo = true) { harness ->
            val buildId = saveExternalPair(harness.service, reviewEnabled = true)
            harness.service.startBuildPair(buildId)
            await { harness.service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == buildId }?.state == ProjectTaskState.Completed }
            val runs = harness.service.tasks.value.filter { it.workflowStage in setOf(ProjectWorkflowStage.Build, ProjectWorkflowStage.Review, ProjectWorkflowStage.Verification) }
            val reviewRun = runs.first { it.workflowStage == ProjectWorkflowStage.Review }
            val verifyRun = runs.first { it.workflowStage == ProjectWorkflowStage.Verification }
            assertEquals(reviewRun.cwd, verifyRun.cwd)
            assertTrue(reviewRun.completedChanges?.summary?.files?.any { it.path == "review-edit.txt" } == true)
            assertTrue(verifyRun.prompt.contains("review-edit.txt"))
        }
    }

    @Test
    fun disablingAfterBlockingReviewBypassesItOnlyAfterExplicitResume() = runBlocking {
        withHarness(
            WorkflowAdapter(
                reviewOutcomes = ArrayDeque(listOf("changes")),
                stageDelayMillis = harnessTimeoutMillis(800, 2_500, 4_000),
            ),
        ) { harness ->
            val buildId = saveExternalPair(harness.service, reviewEnabled = true)
            harness.service.startBuildPair(buildId)
            await {
                harness.service.tasks.value.any { it.workflowStage == ProjectWorkflowStage.Review && it.status == AgentStatus.Working }
            }
            harness.service.pauseBuildPair(buildId)
            await {
                val workflow = harness.service.projects.value["project-1"] ?: return@await false
                val build = workflow.tasks.firstOrNull { it.id == buildId } ?: return@await false
                val review = workflow.tasks.firstOrNull { it.id == build.linkedReviewTaskId }
                build.state == ProjectTaskState.Paused && review?.reviewVerdicts?.lastOrNull()?.status == ProjectReviewStatus.ChangesRequested
            }
            val runCount = awaitStableTaskCount(harness.service)
            editReviewSetting(harness.service, buildId, enabled = false)
            assertStaysAt(runCount, "disabling Review must not launch Verification") { harness.service.tasks.value.size }

            harness.service.resumeBuildPair(buildId)
            await { harness.service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == buildId }?.state == ProjectTaskState.Completed }
            val workflow = harness.service.projects.value.getValue("project-1")
            val build = workflow.tasks.first { it.id == buildId }
            val review = workflow.tasks.first { it.id == build.linkedReviewTaskId }
            assertEquals(1, build.attempts.size)
            assertEquals(ProjectTaskState.Disabled, review.state)
            assertEquals(1, workflow.tasks.first { it.id == build.linkedVerificationTaskId }.attempts.size)
        }
    }

    @Test
    fun reviewProcessFailurePausesWithoutLaunchingVerification() = runBlocking {
        withHarness(WorkflowAdapter(failStage = ProjectWorkflowStage.Review)) { harness ->
            val buildId = saveExternalPair(harness.service, reviewEnabled = true)
            harness.service.startBuildPair(buildId)
            await { harness.service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == buildId }?.state == ProjectTaskState.NeedsAttention }
            val workflow = harness.service.projects.value.getValue("project-1")
            val build = workflow.tasks.first { it.id == buildId }
            val review = workflow.tasks.first { it.id == build.linkedReviewTaskId }
            val verification = workflow.tasks.first { it.id == build.linkedVerificationTaskId }
            assertEquals(1, review.attempts.size)
            assertTrue(review.reviewVerdicts.isEmpty())
            assertTrue(verification.attempts.isEmpty())
            assertTrue(build.paused)
        }
    }

    @Test
    fun specFeedsFreshBuildVerificationRunsUntilPassingVerdictAndReusesOneWorktree() = runBlocking {
        withHarness(WorkflowAdapter(verificationOutcomes = ArrayDeque(listOf("failed", "passed"))), gitRepo = true) { harness ->
            val service = harness.service
            service.updateScratchpad("project-1", "Keep the public API stable")
            val specId = service.saveSpec(
                ProjectSpecDraft(
                    projectId = "project-1",
                    title = "Plan typed workflows",
                    brief = "Design typed project tasks",
                    profile = specProfile(),
                    includeScratchpad = true,
                ),
            )
            service.runSpec(specId)
            await { service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == specId }?.planVersions?.size == 1 }
            val firstVersion = service.projects.value.getValue("project-1").tasks.first { it.id == specId }.planVersions.single()
            service.runSpec(specId, "Add explicit recovery behavior")
            await { service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == specId }?.planVersions?.size == 2 }
            val spec = service.projects.value.getValue("project-1").tasks.first { it.id == specId }
            assertEquals(AgentSandboxMode.ReadOnly, spec.profile.sandboxMode)
            assertTrue(spec.attempts.all { it.scratchpadSnapshot == "Keep the public API stable" })
            assertEquals(listOf(1, 2), spec.planVersions.map { it.version })
            assertEquals(firstVersion, spec.planVersions.first(), "revisions must never mutate older plan artifacts")
            val frozenPlan = spec.planVersions.last()

            val buildId = service.saveBuildPair(
                ProjectBuildPairDraft(
                    projectId = "project-1",
                    title = "Build typed workflows",
                    plan = ProjectPlanSnapshot(frozenPlan.text, specId, frozenPlan.version, "Plan typed workflows · v1"),
                    buildNotes = "Preserve old agent chats",
                    verificationInstructions = "Compile and run desktop tests",
                    buildProfile = buildProfile(useWorktree = true),
                    verificationProfile = verifyProfile(),
                    includeScratchpadInBuild = true,
                    includeScratchpadInVerification = false,
                ),
            )
            val draft = service.projects.value.getValue("project-1").tasks.first { it.id == buildId }
            assertEquals(ProjectTaskState.Draft, draft.state)
            val verificationId = requireNotNull(draft.linkedVerificationTaskId)
            assertTrue(service.projects.value.getValue("project-1").tasks.any { it.id == verificationId })

            service.startBuildPair(buildId)
            await {
                service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == buildId }?.state == ProjectTaskState.Completed
            }

            val workflow = service.projects.value.getValue("project-1")
            val build = workflow.tasks.first { it.id == buildId }
            val verification = workflow.tasks.first { it.id == verificationId }
            assertEquals(2, build.attempts.size)
            assertEquals(2, verification.attempts.size)
            assertEquals(listOf(ProjectVerificationStatus.Failed, ProjectVerificationStatus.Passed), verification.verdicts.map { it.status })
            assertEquals(ProjectTaskState.Completed, verification.state)
            assertEquals("Keep the public API stable", build.attempts.first().scratchpadSnapshot)
            assertTrue(verification.attempts.all { it.scratchpadSnapshot == null })
            assertTrue(build.planSnapshot?.text == frozenPlan.text)

            val workflowRuns = service.tasks.value.filter { it.workflowTaskId in setOf(buildId, verificationId) }
            assertEquals(4, workflowRuns.size)
            assertEquals(4, workflowRuns.map { it.id }.distinct().size, "every stage must be a fresh agent run")
            assertEquals(1, workflowRuns.count { it.ownsWorktree })
            assertTrue(workflowRuns.map { it.worktreePath }.distinct().size == 1)
            assertTrue(workflowRuns.all { it.worktreePath == build.worktreePath })
            assertTrue(workflowRuns.filter { it.workflowStage == ProjectWorkflowStage.Build }.all { it.model == "gpt-5.6-terra" })
            assertTrue(workflowRuns.filter { it.workflowStage == ProjectWorkflowStage.Verification }.all { it.model == "gpt-5.6-luna" })
            assertNotEquals(harness.projectDir.absolutePath, build.worktreePath)
            assertTrue(workflowRuns.filter { it.workflowStage == ProjectWorkflowStage.Verification }.all { it.prompt.contains("verification.json") })
        }
    }

    @Test
    fun buildWithoutVerificationCompletesAfterTheBuildRun() = runBlocking {
        withHarness(WorkflowAdapter()) { harness ->
            val buildId = harness.service.saveBuildPair(
                ProjectBuildPairDraft(
                    projectId = "project-1",
                    title = "Build without verification",
                    plan = ProjectPlanSnapshot("Implement the focused change"),
                    buildNotes = "",
                    verificationInstructions = "",
                    buildProfile = buildProfile(useWorktree = false),
                    verificationProfile = verifyProfile(),
                ),
            )
            val draft = harness.service.projects.value.getValue("project-1").tasks.first { it.id == buildId }
            assertEquals(null, draft.linkedVerificationTaskId)

            harness.service.startBuildPair(buildId)
            val buildRun = awaitValue {
                harness.service.tasks.value.firstOrNull { it.workflowStage == ProjectWorkflowStage.Build }
            }
            assertEquals(AgentLaneKind.Terminal, buildRun.lane, "status=${buildRun.status} error=${buildRun.errorMessage}")
            await {
                harness.service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == buildId }?.state ==
                    ProjectTaskState.Completed
            }

            val workflowRuns = harness.service.tasks.value.filter { it.workflowTaskId == buildId }
            assertEquals(1, workflowRuns.size)
            assertEquals(ProjectWorkflowStage.Build, workflowRuns.single().workflowStage)
        }
    }

    @Test
    fun addingVerificationToCompletedBuildReopensForVerification() = runBlocking {
        withHarness(WorkflowAdapter()) { harness ->
            val buildId = harness.service.saveBuildPair(
                ProjectBuildPairDraft(
                    projectId = "project-1",
                    title = "Build without verification",
                    plan = ProjectPlanSnapshot("Implement the focused change"),
                    buildNotes = "",
                    verificationInstructions = "",
                    buildProfile = buildProfile(useWorktree = false),
                    verificationProfile = verifyProfile(),
                ),
            )
            harness.service.startBuildPair(buildId)
            await {
                harness.service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == buildId }?.state ==
                    ProjectTaskState.Completed
            }

            val completed = harness.service.projects.value.getValue("project-1").tasks.first { it.id == buildId }
            harness.service.saveBuildPair(
                ProjectBuildPairDraft(
                    projectId = "project-1",
                    title = completed.title,
                    plan = requireNotNull(completed.planSnapshot),
                    buildNotes = completed.buildNotes,
                    verificationInstructions = "Run focused checks",
                    buildProfile = completed.profile,
                    verificationProfile = verifyProfile(),
                    buildTaskId = buildId,
                ),
            )
            val workflow = harness.service.projects.value.getValue("project-1")
            val build = workflow.tasks.first { it.id == buildId }
            val verification = workflow.tasks.first { it.id == build.linkedVerificationTaskId }
            assertEquals(ProjectTaskState.Paused, build.state)
            assertTrue(build.paused)
            assertEquals(ProjectTaskState.Draft, verification.state)

            harness.service.resumeBuildPair(buildId)
            await {
                harness.service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == buildId }?.state ==
                    ProjectTaskState.Completed
            }
            val verificationRuns = harness.service.tasks.value.filter {
                it.workflowTaskId == build.linkedVerificationTaskId
            }
            assertEquals(1, verificationRuns.count { it.workflowStage == ProjectWorkflowStage.Verification })
        }
    }

    @Test
    fun specDefaultsToPlanModeAndAttachesInstalledGrillSkills() = runBlocking {
        val adapter = WorkflowAdapter(kind = AgentKind.ClaudeCode)
        withHarness(
            adapter = adapter,
            projectSetup = { projectDir ->
                File(projectDir, ".claude/skills/grill-me/SKILL.md").apply {
                    parentFile.mkdirs()
                    writeText("---\nname: grill-me\ndescription: sharpen the plan\n---\n")
                }
                File(projectDir, ".claude/skills/grilling/SKILL.md").apply {
                    parentFile.mkdirs()
                    writeText("---\nname: grilling\ndescription: interview the user\n---\n")
                }
            },
        ) { harness ->
            val specId = harness.service.saveSpec(
                ProjectSpecDraft(
                    projectId = "project-1",
                    title = "Plan with questions",
                    brief = "Produce a decision-complete implementation plan",
                    profile = specProfile().copy(agent = AgentKind.ClaudeCode),
                    grillMeEnabled = true,
                ),
            )
            harness.service.runSpec(specId)
            await { harness.service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == specId }?.state == ProjectTaskState.Completed }

            val run = adapter.launched.single()
            assertTrue(run.planMode)
            assertEquals(AgentAutonomy.ReadOnly, run.autonomy)
            assertEquals(AgentSandboxMode.ReadOnly, run.sandboxMode)
            assertEquals(listOf("grill-me", "grilling"), run.skills.map { it.name })
            assertTrue(run.prompt.contains("plan.md"))
            assertTrue(run.prompt.contains("grill", ignoreCase = true))
        }
    }

    @Test
    fun specHonorsExplicitSkipPermissionsChoice() = runBlocking {
        val adapter = WorkflowAdapter(kind = AgentKind.ClaudeCode)
        withHarness(adapter = adapter) { harness ->
            val specId = harness.service.saveSpec(
                ProjectSpecDraft(
                    projectId = "project-1",
                    title = "Plan without prompts",
                    brief = "Produce a decision-complete implementation plan",
                    profile = specProfile().copy(agent = AgentKind.ClaudeCode, autonomy = AgentAutonomy.Full, sandboxMode = AgentSandboxMode.None),
                ),
            )
            harness.service.runSpec(specId)
            await { harness.service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == specId }?.state == ProjectTaskState.Completed }

            val run = adapter.launched.single()
            assertFalse(run.planMode)
            assertEquals(AgentAutonomy.Full, run.autonomy)
            assertEquals(AgentSandboxMode.None, run.sandboxMode)
        }
    }

    @Test
    fun specGrillMeWorksWithoutInstalledPortableSkills() = runBlocking {
        val adapter = WorkflowAdapter(kind = AgentKind.Codex)
        withHarness(adapter = adapter) { harness ->
            val specId = harness.service.saveSpec(
                ProjectSpecDraft(
                    projectId = "project-1",
                    title = "Plan with questions",
                    brief = "Produce a decision-complete implementation plan",
                    profile = specProfile().copy(agent = AgentKind.Codex),
                    grillMeEnabled = true,
                ),
            )
            harness.service.runSpec(specId)
            await { harness.service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == specId }?.state == ProjectTaskState.Completed }

            val run = adapter.launched.single()
            assertTrue(run.prompt.contains("plan.md"))
            assertTrue(run.prompt.contains("grill", ignoreCase = true))
            assertTrue(run.prompt.contains("interactive", ignoreCase = true) || run.prompt.contains("plan.md"))
        }
    }

    @Test
    fun fifthFailedVerificationStopsInNeedsAttention() = runBlocking {
        withHarness(WorkflowAdapter(verificationOutcomes = ArrayDeque(List(5) { "failed" }))) { harness ->
            val buildId = saveExternalPair(harness.service)
            harness.service.startBuildPair(buildId)
            await {
                harness.service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == buildId }?.state == ProjectTaskState.NeedsAttention
            }
            val workflow = harness.service.projects.value.getValue("project-1")
            val build = workflow.tasks.first { it.id == buildId }
            val verification = workflow.tasks.first { it.id == build.linkedVerificationTaskId }
            assertEquals(5, build.attempts.size)
            assertEquals(5, verification.attempts.size)
            assertEquals(5, verification.verdicts.size)
            assertTrue(build.paused)
            assertTrue(build.lastError?.contains("5 times") == true)

            val runCount = awaitStableTaskCount(harness.service)
            harness.service.resumeBuildPair(buildId)
            assertStaysAt(runCount, "the hard verification limit must not spend on another Build") { harness.service.tasks.value.size }
        }
    }

    @Test
    fun invalidVerifierOutputNeverCompletesBuildOrSchedulesAnotherStage() = runBlocking {
        listOf("malformed", "contradictory", "trailing").forEach { outcome ->
            withHarness(WorkflowAdapter(verificationOutcomes = ArrayDeque(listOf(outcome)))) { harness ->
                val buildId = saveExternalPair(harness.service)
                harness.service.startBuildPair(buildId)
                await {
                    harness.service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == buildId }?.state == ProjectTaskState.NeedsAttention
                }
                val workflow = harness.service.projects.value.getValue("project-1")
                val build = workflow.tasks.first { it.id == buildId }
                val verification = workflow.tasks.first { it.id == build.linkedVerificationTaskId }
                assertEquals(1, build.attempts.size, outcome)
                assertEquals(1, verification.attempts.size, outcome)
                assertTrue(verification.verdicts.isEmpty(), outcome)
                assertFalse(build.state == ProjectTaskState.Completed, outcome)
            }
        }
    }

    @Ignore("Reported cost is no longer injected via headless TaskResult events")
    @Test
    fun reportedCostGuardrailStopsBeforeSchedulingTheNextStage() = runBlocking {
        withHarness(WorkflowAdapter(reportedCostUsd = 1.0)) { harness ->
            val buildId = harness.service.saveBuildPair(
                ProjectBuildPairDraft(
                    projectId = "project-1",
                    title = "Guarded implementation",
                    plan = ProjectPlanSnapshot("Implement the guarded change"),
                    buildNotes = "",
                    verificationInstructions = "Run the focused checks",
                    buildProfile = buildProfile(useWorktree = false),
                    verificationProfile = verifyProfile(),
                    maxBudgetUsd = 0.5,
                ),
            )
            harness.service.startBuildPair(buildId)
            await {
                harness.service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == buildId }?.state == ProjectTaskState.NeedsAttention
            }
            val workflow = harness.service.projects.value.getValue("project-1")
            val build = workflow.tasks.first { it.id == buildId }
            val verification = workflow.tasks.first { it.id == build.linkedVerificationTaskId }
            assertEquals(1, build.attempts.size)
            assertTrue(verification.attempts.isEmpty())
            assertTrue(build.lastError?.contains("cost") == true)
        }
    }

    @Test
    fun failedBuildProcessPausesThePairWithoutLaunchingVerification() = runBlocking {
        withHarness(WorkflowAdapter(failStage = ProjectWorkflowStage.Build)) { harness ->
            val buildId = saveExternalPair(harness.service)
            harness.service.startBuildPair(buildId)
            await { harness.service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == buildId }?.state == ProjectTaskState.NeedsAttention }
            val workflow = harness.service.projects.value.getValue("project-1")
            val build = workflow.tasks.first { it.id == buildId }
            val verification = workflow.tasks.first { it.id == build.linkedVerificationTaskId }
            assertEquals(1, build.attempts.size)
            assertTrue(verification.attempts.isEmpty())
            assertTrue(build.paused)
        }
    }

    @Test
    fun pauseLetsTheCurrentBuildFinishAndResumeContinuesWithVerification() = runBlocking {
        withHarness(
            WorkflowAdapter(stageDelayMillis = harnessTimeoutMillis(800, 2_500, 4_000)),
        ) { harness ->
            val buildId = saveExternalPair(harness.service)
            harness.service.startBuildPair(buildId)
            await { harness.service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == buildId }?.state == ProjectTaskState.Running }
            harness.service.pauseBuildPair(buildId)
            await { harness.service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == buildId }?.state == ProjectTaskState.Paused }
            var workflow = harness.service.projects.value.getValue("project-1")
            var build = workflow.tasks.first { it.id == buildId }
            var verification = workflow.tasks.first { it.id == build.linkedVerificationTaskId }
            assertEquals(1, build.attempts.size)
            assertTrue(verification.attempts.isEmpty())

            harness.service.resumeBuildPair(buildId)
            await { harness.service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == buildId }?.state == ProjectTaskState.Completed }
            workflow = harness.service.projects.value.getValue("project-1")
            build = workflow.tasks.first { it.id == buildId }
            verification = workflow.tasks.first { it.id == build.linkedVerificationTaskId }
            assertEquals(1, build.attempts.size)
            assertEquals(1, verification.attempts.size)
        }
    }

    @Test
    fun stopCurrentTerminatesTheRunAndRequiresAttention() = runBlocking {
        withHarness(
            WorkflowAdapter(
                // Hold the build open so stopBuildPair reliably lands mid-run. A short
                // sleep races under loaded macOS CI where start/observe can exceed the
                // delay, letting the build finish before the stop arrives and stranding
                // the NeedsAttention await on its 900s macOS-CI timeout.
                stageDelayMillis = 400,
                buildKeepAliveSeconds = (harnessTimeoutMillis(60_000, 180_000, 300_000) / 1_000L).toInt(),
            ),
        ) { harness ->
            val buildId = saveExternalPair(harness.service)
            harness.service.startBuildPair(buildId)
            await { harness.service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == buildId }?.state == ProjectTaskState.Running }
            harness.service.stopBuildPair(buildId)
            await { harness.service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == buildId }?.state == ProjectTaskState.NeedsAttention }
            val run = harness.service.tasks.value.single { it.workflowTaskId == buildId }
            await { harness.service.tasks.value.first { it.id == run.id }.status == AgentStatus.Done }
            assertStaysAt(
                expected = ProjectTaskState.NeedsAttention,
                message = "stopped build must remain in NeedsAttention after reconcile",
            ) {
                harness.service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == buildId }?.state
            }
            val workflow = harness.service.projects.value.getValue("project-1")
            val build = workflow.tasks.first { it.id == buildId }
            val verification = workflow.tasks.first { it.id == build.linkedVerificationTaskId }
            assertEquals(ProjectTaskState.NeedsAttention, build.state)
            assertTrue(build.paused)
            assertTrue(verification.attempts.isEmpty())
        }
    }

    @Test
    fun runSpecDoesNotSurfaceWorkflowStageFailedWhileLaunching() = runBlocking {
        // createAndStart returns with status=null before launchRun promotes to Working.
        // reconcileWorkflowRun must treat that as queued, not as a failed stage.
        withHarness(WorkflowAdapter(stageDelayMillis = 400)) { harness ->
            val service = harness.service
            val specId = service.saveSpec(
                ProjectSpecDraft(
                    projectId = "project-1",
                    title = "Plan typed workflows",
                    brief = "Design typed project tasks",
                    profile = specProfile(),
                ),
            )
            service.runSpec(specId)
            val spec = service.projects.value.getValue("project-1").tasks.first { it.id == specId }
            assertTrue(
                spec.state == ProjectTaskState.Queued || spec.state == ProjectTaskState.Running,
                "expected Queued/Running immediately after runSpec, got ${spec.state}",
            )
            assertEquals(null, spec.lastError)
            await { service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == specId }?.planVersions?.size == 1 }
            assertEquals(null, service.projects.value.getValue("project-1").tasks.first { it.id == specId }.lastError)
        }
    }

    @Test
    fun stoppingAndDeletingASpecRefineRestoresCompletedAndDropsTheAttempt() = runBlocking {
        withHarness(
            WorkflowAdapter(stageDelayMillis = harnessTimeoutMillis(2_000, 10_000, 20_000)),
        ) { harness ->
            val service = harness.service
            val specId = service.saveSpec(
                ProjectSpecDraft(
                    projectId = "project-1",
                    title = "Plan typed workflows",
                    brief = "Design typed project tasks",
                    profile = specProfile(),
                ),
            )
            service.runSpec(specId)
            await { service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == specId }?.planVersions?.size == 1 }
            assertEquals(ProjectTaskState.Completed, service.projects.value.getValue("project-1").tasks.first { it.id == specId }.state)

            service.runSpec(specId, "Tighten the recovery section")
            await { service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == specId }?.state == ProjectTaskState.Running }
            val refineRun = service.tasks.value.single { it.workflowTaskId == specId && it.status == AgentStatus.Working }
            service.stop(refineRun.id)
            await {
                val spec = service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == specId }
                spec?.state == ProjectTaskState.Completed &&
                    service.tasks.value.firstOrNull { it.id == refineRun.id }?.status == AgentStatus.Done
            }
            var spec = service.projects.value.getValue("project-1").tasks.first { it.id == specId }
            assertEquals(1, spec.planVersions.size)
            assertEquals(2, spec.attempts.size)
            assertEquals(null, spec.lastError)

            service.delete(refineRun.id, removeWorktree = false)
            spec = service.projects.value.getValue("project-1").tasks.first { it.id == specId }
            assertEquals(ProjectTaskState.Completed, spec.state)
            assertEquals(1, spec.attempts.size)
            assertEquals(spec.planVersions.single().runId, spec.attempts.single().runId)
            assertEquals(null, spec.lastError)
            assertTrue(service.tasks.value.none { it.id == refineRun.id })
        }
    }

    @Test
    fun migratesLegacyNotesIntoScratchpadOnceBeforeClearingThem() = runBlocking {
        val config = MutableActionConfig(
            ActionsConfig(
                projects = listOf(
                    ActionProject(
                        id = "project-1",
                        name = "Andy",
                        contextDir = File(".").absolutePath,
                        notes = listOf(
                            ProjectNote("note-1", "Open item", "First line\n\nSecond line", completed = false),
                            ProjectNote("note-2", "Finished item", "Already shipped", completed = true),
                        ),
                    ),
                ),
            ),
        )
        withHarness(WorkflowAdapter(), actionConfig = config) { harness ->
            await { harness.service.projects.value["project-1"]?.legacyNotesMigrated == true }
            val scratchpad = harness.service.projects.value.getValue("project-1").scratchpad
            assertEquals(
                "## Migrated todos\n- [ ] Open item\n  First line\n  \n  Second line\n- [x] Finished item\n  Already shipped",
                scratchpad,
            )
            assertTrue(config.value.projects.single().notes.isEmpty())
            val persisted = harness.store.load().projectWorkflows.getValue("project-1")
            assertTrue(persisted.legacyNotesMigrated)
            assertEquals(scratchpad, persisted.scratchpad)

            harness.service.ensureProject("project-1")
            // Re-ensuring must not re-migrate. Wait for the reload to settle back to the
            // migrated scratchpad, then confirm exactly one header holds steady.
            await { harness.service.projects.value["project-1"]?.scratchpad?.contains("## Migrated todos") == true }
            assertStaysAt(1, "re-ensuring the project must not duplicate the migrated todos header") {
                harness.service.projects.value.getValue("project-1").scratchpad.lines().count { it == "## Migrated todos" }
            }
        }
    }

    @Test
    fun migrationRestartClearsLegacyNotesAfterTheMarkerWasAlreadyPersisted() = runBlocking {
        val root = File.createTempFile("andy-workflow-migration-restart", null).also { it.delete(); it.mkdirs() }
        val projectDir = File(root, "project").apply { mkdirs() }
        val store = DesktopAgentTaskStore(File(root, "agents.db"))
        store.save(
            AgentStoreState(
                // Cover every AgentKind so init-time locateAll never probes real CLIs.
                binaryOverrides = harnessBinaryOverrides(),
                    providerDefaults = harnessTerminalProviderDefaults(),
                projectWorkflows = mapOf(
                    "project-1" to app.andy.model.ProjectWorkflowState(
                        projectId = "project-1",
                        scratchpad = "Existing text\n\n## Migrated todos\n- [ ] Preserved item",
                        legacyNotesMigrated = true,
                    ),
                ),
            ),
        )
        val config = MutableActionConfig(
            ActionsConfig(
                projects = listOf(
                    ActionProject(
                        "project-1",
                        "Project",
                        projectDir.absolutePath,
                        notes = listOf(ProjectNote("note-1", "Preserved item", "", completed = false)),
                    ),
                ),
            ),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        var service: DesktopAgentRunService? = null
        try {
            service = DesktopAgentRunService(
                scope, store, AgentCliLocator(), mapOf(AgentKind.Codex to WorkflowAdapter()), WorktreeManager(File(root, "worktrees")),
                WorkflowFakeMcp, WorkflowWorkspaceStore, config, enableProbes = false,
                terminalMode = AgentTerminalMode.DirectPty,
                artifactPollIntervalMs = WORKFLOW_ARTIFACT_POLL_MS,
                artifactWaitMs = WORKFLOW_ARTIFACT_WAIT_MS,
            )
            service.ensureProject("project-1")
            await { config.value.projects.single().notes.isEmpty() }
            val scratchpad = service.projects.value.getValue("project-1").scratchpad
            assertEquals(1, scratchpad.lines().count { it == "## Migrated todos" })
        } finally {
            runCatching { service?.close() }
            scope.cancel()
            root.deleteRecursively()
        }
    }

    @Test
    fun recoveryFollowUpImagesAttachToBuildRun() = runBlocking {
        val adapter = WorkflowAdapter()
        withHarness(adapter) { harness ->
            val buildId = saveExternalPair(harness.service, reviewEnabled = true)
            harness.service.startBuildPair(buildId)
            await {
                harness.service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == buildId }?.state == ProjectTaskState.Completed
            }

            val imagePaths = listOf("/tmp/rotation-bug.png", "/tmp/toast-missing.jpg")
            harness.service.startRecoveryFollowUp(buildId, "The confirmation toast never appears after rotation.", imagePaths)
            await { adapter.launched.any { it.workflowTaskId == buildId && it.workflowAttempt == 2 } }
            val run = adapter.launched.first { it.workflowTaskId == buildId && it.workflowAttempt == 2 }
            assertEquals(imagePaths, run.imagePaths)
            assertTrue(run.prompt.contains("confirmation toast never appears after rotation"))
        }
    }

    @Test
    fun recoveryFollowUpWorksForBuildCreatedFromSpec() = runBlocking {
        withHarness(WorkflowAdapter()) { harness ->
            val service = harness.service
            val specId = service.saveSpec(
                ProjectSpecDraft(
                    projectId = "project-1",
                    title = "Plan recovery follow-up",
                    brief = "Design a change that will need a tested fix thread",
                    profile = specProfile(),
                ),
            )
            service.runSpec(specId)
            await { service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == specId }?.planVersions?.size == 1 }
            val plan = service.projects.value.getValue("project-1").tasks.first { it.id == specId }.planVersions.single()
            val buildId = service.saveBuildPair(
                ProjectBuildPairDraft(
                    projectId = "project-1",
                    title = "Build from spec",
                    plan = ProjectPlanSnapshot(plan.text, specId, plan.version, "Plan recovery follow-up · v1"),
                    buildNotes = "",
                    verificationInstructions = "Run deterministic checks",
                    buildProfile = buildProfile(useWorktree = false),
                    verificationProfile = verifyProfile(),
                ),
            )
            service.startBuildPair(buildId)
            await {
                service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == buildId }?.state == ProjectTaskState.Completed
            }

            val error = service.startRecoveryFollowUp(buildId, "The empty-state copy is wrong after the first run.")
            assertEquals(null, error)
            await {
                service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == buildId }?.state == ProjectTaskState.Paused
            }
            val workflow = service.projects.value.getValue("project-1")
            val build = workflow.tasks.first { it.id == buildId }
            assertEquals(specId, build.linkedSpecTaskId)
            assertTrue(build.recoveryMode)
            assertTrue(build.attempts.last().isRecoveryFollowUp)
            val verification = workflow.tasks.first { it.id == build.linkedVerificationTaskId }
            assertEquals(ProjectTaskState.Completed, verification.state)
            assertFalse(verification.isInFlight)
            assertFalse(verification.isActive, "completed verification must not look active after recovery")
        }
    }

    @Test
    fun pauseAfterBuildCompletesDoesNotLeaveVerificationWaiting() = runBlocking {
        withHarness(
            WorkflowAdapter(
                // Hold until completeWorkflowRun force-kills; same CI race as manualComplete.
                buildKeepAliveSeconds = (harnessTimeoutMillis(60_000, 180_000, 300_000) / 1_000L).toInt(),
                reviewOutcomes = ArrayDeque(listOf("approved")),
            ),
        ) { harness ->
            val buildId = saveExternalPair(harness.service, reviewEnabled = true)
            harness.service.startBuildPair(buildId)
            val buildRun = awaitValue {
                harness.service.tasks.value.firstOrNull {
                    it.workflowStage == ProjectWorkflowStage.Build && it.isActive
                }
            }
            harness.service.pauseBuildPair(buildId)
            // Finish the build while paused so reconcile parks the pair without starting review.
            harness.service.completeWorkflowRun(buildRun.id)
            await {
                harness.service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == buildId }?.state ==
                    ProjectTaskState.Paused
            }
            val workflow = harness.service.projects.value.getValue("project-1")
            val build = workflow.tasks.first { it.id == buildId }
            val verification = workflow.tasks.first { it.id == build.linkedVerificationTaskId }
            assertEquals(ProjectTaskState.Paused, build.state)
            assertEquals(ProjectTaskState.Paused, verification.state, "parked verification must pause with the pair")
            assertFalse(verification.isActive)
            assertEquals(0, workflow.tasks.first { it.id == build.linkedReviewTaskId }.attempts.size)
        }
    }

    @Test
    fun specBriefImagesPersistAndAttachToPlanningRun() = runBlocking {
        val adapter = WorkflowAdapter()
        withHarness(adapter) { harness ->
            val imagePaths = listOf("/tmp/spec-mockup.png", "/tmp/spec-wireframe.jpg")
            val specId = harness.service.saveSpec(
                ProjectSpecDraft(
                    projectId = "project-1",
                    title = "Plan with references",
                    brief = "Match the attached mockups",
                    profile = specProfile(),
                    imagePaths = imagePaths,
                ),
            )
            val saved = harness.service.projects.value.getValue("project-1").tasks.first { it.id == specId }
            assertEquals(imagePaths, saved.imagePaths)

            harness.service.runSpec(specId)
            await { adapter.launched.any { it.workflowTaskId == specId } }
            val run = adapter.launched.first { it.workflowTaskId == specId }
            assertEquals(imagePaths, run.imagePaths)
            assertTrue(run.prompt.contains("Match the attached mockups"))
        }
    }

    @Test
    fun workflowDeletionPreservesRequiredPairingAndRequiresSpecCascade() = runBlocking {
        withHarness(WorkflowAdapter()) { harness ->
            val specId = harness.service.saveSpec(
                ProjectSpecDraft("project-1", "Plan deletion", "Plan the linked workflow", specProfile()),
            )
            val plan = ProjectPlanSnapshot("Implement the linked workflow", specId, 1, "Plan deletion · v1")
            val buildId = harness.service.saveBuildPair(
                ProjectBuildPairDraft(
                    "project-1", "Linked build", plan, "", "Run the checks",
                    buildProfile(false), verifyProfile(),
                ),
            )
            harness.service.deleteTask(specId, cascade = false)
            assertEquals(3, harness.service.projects.value.getValue("project-1").tasks.size)

            harness.service.deleteTask(specId, cascade = true)
            assertTrue(harness.service.projects.value.getValue("project-1").tasks.isEmpty())

            val externalBuildId = saveExternalPair(harness.service)
            val verificationId = harness.service.projects.value.getValue("project-1").tasks
                .first { it.id == externalBuildId }.linkedVerificationTaskId!!
            harness.service.deleteTask(verificationId)
            assertTrue(harness.service.projects.value.getValue("project-1").tasks.isEmpty())
            assertFalse(harness.service.tasks.value.any { it.workflowTaskId in setOf(buildId, externalBuildId, verificationId) })
        }
    }

    @Test
    fun stoppingBlockedAcpSpecRunFinalizesEvenWhenFinishedAtIsSet() = runBlocking {
        val root = File.createTempFile("andy-blocked-acp-stop", null).also { it.delete(); it.mkdirs() }
        val projectDir = File(root, "project").apply { mkdirs() }
        val run = AgentTask(
            id = "run-spec-blocked",
            title = "Spec: add MCP",
            prompt = "Plan external MCP support",
            agent = AgentKind.ClaudeCode,
            projectId = "project-1",
            cwd = projectDir.absolutePath,
            originDir = projectDir.absolutePath,
            lane = AgentLaneKind.Acp,
            planMode = true,
            status = AgentStatus.Blocked,
            userInputRequest = AgentUserInputRequest(
                id = "q1",
                origin = AgentUserInputOrigin.Artifact,
                questions = listOf(
                    AgentUserInputQuestion(
                        id = "consumption_model",
                        question = "How should external MCP servers get used?",
                        options = emptyList(),
                    ),
                ),
            ),
            workflowTaskId = "spec-blocked",
            workflowStage = ProjectWorkflowStage.Spec,
            createdAtMillis = 1,
            finishedAtMillis = 2,
            exitCode = 0,
        )
        val spec = app.andy.model.ProjectTask(
            id = "spec-blocked",
            projectId = "project-1",
            kind = ProjectTaskKind.Spec,
            title = "add MCP",
            instructions = "Plan it",
            profile = specProfile().copy(agent = AgentKind.ClaudeCode),
            includeScratchpad = false,
            state = ProjectTaskState.Waiting,
            attempts = listOf(
                app.andy.model.ProjectTaskAttempt(
                    runId = run.id,
                    stage = ProjectWorkflowStage.Spec,
                    attempt = 1,
                    prompt = run.prompt,
                    profile = specProfile().copy(agent = AgentKind.ClaudeCode),
                    createdAtMillis = 1,
                ),
            ),
            createdAtMillis = 1,
            updatedAtMillis = 2,
        )
        val store = DesktopAgentTaskStore(File(root, "agents.db"))
        store.save(
            AgentStoreState(
                tasks = listOf(run),
                binaryOverrides = harnessBinaryOverrides(),
                    providerDefaults = harnessTerminalProviderDefaults(),
                projectWorkflows = mapOf(
                    "project-1" to app.andy.model.ProjectWorkflowState("project-1", tasks = listOf(spec)),
                ),
            ),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        var service: DesktopAgentRunService? = null
        try {
            service = DesktopAgentRunService(
                scope = scope,
                store = store,
                locator = AgentCliLocator(),
                adapters = mapOf(AgentKind.ClaudeCode to WorkflowAdapter(kind = AgentKind.ClaudeCode)),
                worktrees = WorktreeManager(File(root, "worktrees")),
                mcp = WorkflowFakeMcp,
                workspaceStore = WorkflowWorkspaceStore,
                actionConfig = MutableActionConfig(
                    ActionsConfig(projects = listOf(ActionProject("project-1", "Test project", projectDir.absolutePath))),
                ),
                enableProbes = false,
                terminalMode = AgentTerminalMode.DirectPty,
            )
            service.ensureProject("project-1")
            assertEquals(AgentStatus.Blocked, service.tasks.value.single { it.id == run.id }.status)
            service.stop(run.id)
            await {
                val stopped = service.tasks.value.firstOrNull { it.id == run.id } ?: return@await false
                stopped.status == AgentStatus.Done &&
                    stopped.stoppedByUser &&
                    stopped.userInputRequest == null
            }
            await {
                service.projects.value["project-1"]?.tasks?.firstOrNull { it.id == spec.id }?.state ==
                    ProjectTaskState.NeedsAttention
            }
        } finally {
            runCatching { service?.close() }
            scope.cancel()
            root.deleteRecursively()
        }
    }

    @Test
    fun deleteTaskAbandonsWaitingSpecBlockedOnGrillMe() = runBlocking {
        val root = File.createTempFile("andy-waiting-spec-delete", null).also { it.delete(); it.mkdirs() }
        val projectDir = File(root, "project").apply { mkdirs() }
        val run = AgentTask(
            id = "run-spec-waiting-delete",
            title = "Spec: add MCP",
            prompt = "Plan external MCP support",
            agent = AgentKind.ClaudeCode,
            projectId = "project-1",
            cwd = projectDir.absolutePath,
            originDir = projectDir.absolutePath,
            lane = AgentLaneKind.Acp,
            planMode = true,
            status = AgentStatus.Blocked,
            userInputRequest = AgentUserInputRequest(
                id = "q1",
                origin = AgentUserInputOrigin.Artifact,
                questions = listOf(
                    AgentUserInputQuestion(
                        id = "consumption_model",
                        question = "How should external MCP servers get used?",
                        options = emptyList(),
                    ),
                ),
            ),
            workflowTaskId = "spec-waiting-delete",
            workflowStage = ProjectWorkflowStage.Spec,
            createdAtMillis = 1,
            finishedAtMillis = 2,
            exitCode = 0,
        )
        val profile = specProfile().copy(agent = AgentKind.ClaudeCode)
        val spec = app.andy.model.ProjectTask(
            id = "spec-waiting-delete",
            projectId = "project-1",
            kind = ProjectTaskKind.Spec,
            title = "add MCP",
            instructions = "Plan it",
            profile = profile,
            includeScratchpad = false,
            state = ProjectTaskState.Waiting,
            attempts = listOf(
                app.andy.model.ProjectTaskAttempt(
                    runId = run.id,
                    stage = ProjectWorkflowStage.Spec,
                    attempt = 1,
                    prompt = run.prompt,
                    profile = profile,
                    createdAtMillis = 1,
                ),
            ),
            createdAtMillis = 1,
            updatedAtMillis = 2,
        )
        val store = DesktopAgentTaskStore(File(root, "agents.db"))
        store.save(
            AgentStoreState(
                tasks = listOf(run),
                binaryOverrides = harnessBinaryOverrides(),
                    providerDefaults = harnessTerminalProviderDefaults(),
                projectWorkflows = mapOf(
                    "project-1" to app.andy.model.ProjectWorkflowState("project-1", tasks = listOf(spec)),
                ),
            ),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        var service: DesktopAgentRunService? = null
        try {
            service = DesktopAgentRunService(
                scope = scope,
                store = store,
                locator = AgentCliLocator(),
                adapters = mapOf(AgentKind.ClaudeCode to WorkflowAdapter(kind = AgentKind.ClaudeCode)),
                worktrees = WorktreeManager(File(root, "worktrees")),
                mcp = WorkflowFakeMcp,
                workspaceStore = WorkflowWorkspaceStore,
                actionConfig = MutableActionConfig(
                    ActionsConfig(projects = listOf(ActionProject("project-1", "Test project", projectDir.absolutePath))),
                ),
                enableProbes = false,
                terminalMode = AgentTerminalMode.DirectPty,
            )
            service.ensureProject("project-1")
            assertEquals(ProjectTaskState.Waiting, service.projects.value.getValue("project-1").tasks.single().state)
            service.deleteTask(spec.id, cascade = false)
            assertTrue(service.projects.value.getValue("project-1").tasks.none { it.id == spec.id })
            assertTrue(service.tasks.value.none { it.id == run.id })
        } finally {
            runCatching { service?.close() }
            scope.cancel()
            root.deleteRecursively()
        }
    }

    @Test
    fun repairsSpecWaitingStateWhenPlanningRunFinishedWithPlan() = runBlocking {
        val root = File.createTempFile("andy-spec-waiting-repair", null).also { it.delete(); it.mkdirs() }
        val projectDir = File(root, "project").apply { mkdirs() }
        val plan = "# Cook mode\n\n- Keep screen on in cook mode"
        val run = AgentTask(
            id = "run-spec-done",
            title = "Spec: Cook mode",
            prompt = "Plan cook mode keep-awake",
            agent = AgentKind.Codex,
            projectId = "project-1",
            cwd = projectDir.absolutePath,
            originDir = projectDir.absolutePath,
            planMode = true,
            completedPlanText = plan,
            status = AgentStatus.Done,
            workflowTaskId = "spec-waiting",
            workflowStage = ProjectWorkflowStage.Spec,
            createdAtMillis = 1,
            finishedAtMillis = 2,
        )
        val spec = app.andy.model.ProjectTask(
            id = "spec-waiting",
            projectId = "project-1",
            kind = ProjectTaskKind.Spec,
            title = "Cook mode",
            instructions = "Plan it",
            profile = specProfile(),
            includeScratchpad = false,
            state = ProjectTaskState.Waiting,
            planVersions = listOf(ProjectPlanVersion(1, plan, run.id, 2)),
            createdAtMillis = 1,
            updatedAtMillis = 2,
        )
        val store = DesktopAgentTaskStore(File(root, "agents.db"))
        store.save(
            AgentStoreState(
                tasks = listOf(run),
                binaryOverrides = harnessBinaryOverrides(),
                    providerDefaults = harnessTerminalProviderDefaults(),
                projectWorkflows = mapOf(
                    "project-1" to app.andy.model.ProjectWorkflowState("project-1", tasks = listOf(spec)),
                ),
            ),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        var service: DesktopAgentRunService? = null
        try {
            service = DesktopAgentRunService(
                scope = scope,
                store = store,
                locator = AgentCliLocator(),
                adapters = mapOf(AgentKind.Codex to WorkflowAdapter()),
                worktrees = WorktreeManager(File(root, "worktrees")),
                mcp = WorkflowFakeMcp,
                workspaceStore = WorkflowWorkspaceStore,
                actionConfig = MutableActionConfig(
                    ActionsConfig(projects = listOf(ActionProject("project-1", "Test project", projectDir.absolutePath))),
                ),
                enableProbes = false,
                terminalMode = AgentTerminalMode.DirectPty,
            )
            await {
                service.projects.value["project-1"]?.tasks?.singleOrNull()?.state == ProjectTaskState.Completed
            }
            assertEquals(ProjectTaskState.Completed, service.projects.value["project-1"]?.tasks?.single()?.state)
        } finally {
            runCatching { service?.close() }
            scope.cancel()
            root.deleteRecursively()
        }
    }

    @Test
    fun restartTurnsAnInterruptedVerifierAndItsBuildIntoAttentionWithoutResuming() = runBlocking {
        val root = File.createTempFile("andy-workflow-recovery", null).also { it.delete(); it.mkdirs() }
        val projectDir = File(root, "project").apply { mkdirs() }
        val store = DesktopAgentTaskStore(File(root, "agents.db"))
        val profile = verifyProfile()
        val run = AgentTask(
            id = "run-interrupted-verify",
            title = "Verify interrupted build",
            prompt = "verify it",
            agent = AgentKind.Codex,
            projectId = "project-1",
            cwd = projectDir.absolutePath,
            originDir = projectDir.absolutePath,
            status = AgentStatus.Working,
            createdAtMillis = 20,
            workflowTaskId = "verify-1",
            workflowStage = ProjectWorkflowStage.Verification,
            workflowAttempt = 1,
        )
        val build = app.andy.model.ProjectTask(
            id = "build-1", projectId = "project-1", kind = ProjectTaskKind.Build,
            title = "Interrupted build", instructions = "", profile = buildProfile(false), includeScratchpad = false,
            state = ProjectTaskState.Waiting, linkedVerificationTaskId = "verify-1",
            planSnapshot = ProjectPlanSnapshot("Do the work"), verificationInstructions = "Check it",
            createdAtMillis = 1, updatedAtMillis = 10,
        )
        val verification = app.andy.model.ProjectTask(
            id = "verify-1", projectId = "project-1", kind = ProjectTaskKind.Verification,
            title = "Verify interrupted build", instructions = "Check it", profile = profile, includeScratchpad = false,
            state = ProjectTaskState.Running, linkedBuildTaskId = build.id, verificationInstructions = "Check it",
            attempts = listOf(app.andy.model.ProjectTaskAttempt(run.id, ProjectWorkflowStage.Verification, 1, run.prompt, profile, null, 20)),
            createdAtMillis = 1, updatedAtMillis = 20,
        )
        store.save(
            AgentStoreState(
                tasks = listOf(run),
                binaryOverrides = harnessBinaryOverrides(),
                    providerDefaults = harnessTerminalProviderDefaults(),
                projectWorkflows = mapOf("project-1" to app.andy.model.ProjectWorkflowState("project-1", tasks = listOf(build, verification))),
            ),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        var service: DesktopAgentRunService? = null
        try {
            service = DesktopAgentRunService(
                scope, store, AgentCliLocator(), mapOf(AgentKind.Codex to WorkflowAdapter()), WorktreeManager(File(root, "worktrees")),
                WorkflowFakeMcp, WorkflowWorkspaceStore,
                MutableActionConfig(ActionsConfig(projects = listOf(ActionProject("project-1", "Project", projectDir.absolutePath)))),
                enableProbes = false,
                terminalMode = AgentTerminalMode.DirectPty,
                artifactPollIntervalMs = WORKFLOW_ARTIFACT_POLL_MS,
                artifactWaitMs = WORKFLOW_ARTIFACT_WAIT_MS,
            )
            service.ensureProject("project-1")
            // Recovery reconciles the interrupted run asynchronously; wait for it to settle to
            // NeedsAttention before asserting, then confirm it never spends another run.
            val active = service
            await {
                val recovered = active.projects.value["project-1"]?.tasks ?: return@await false
                recovered.filter { it.id in setOf(build.id, verification.id) }.all { it.state == ProjectTaskState.NeedsAttention } &&
                    recovered.firstOrNull { it.id == build.id }?.paused == true
            }
            assertStaysAt(1, "restart recovery must not launch another paid run") { active.tasks.value.size }
        } finally {
            runCatching { service?.close() }
            scope.cancel()
            root.deleteRecursively()
        }
    }

    private suspend fun saveExternalPair(service: DesktopAgentRunService, reviewEnabled: Boolean = false): String = service.saveBuildPair(
        ProjectBuildPairDraft(
            projectId = "project-1",
            title = "Implement external plan",
            plan = ProjectPlanSnapshot("1. Add the feature\n2. Test it"),
            buildNotes = "",
            verificationInstructions = "Run deterministic checks",
            buildProfile = buildProfile(useWorktree = false),
            verificationProfile = verifyProfile(),
            reviewEnabled = reviewEnabled,
            reviewInstructions = "Flag correctness, security, and scope regressions",
            reviewProfile = reviewProfile(),
        ),
    )

    private suspend fun editReviewSetting(service: DesktopAgentRunService, buildId: String, enabled: Boolean) {
        val workflow = service.projects.value.getValue("project-1")
        val build = workflow.tasks.first { it.id == buildId }
        val review = build.linkedReviewTaskId?.let { id -> workflow.tasks.firstOrNull { it.id == id } }
        val verification = workflow.tasks.first { it.id == build.linkedVerificationTaskId }
        service.saveBuildPair(
            ProjectBuildPairDraft(
                projectId = build.projectId,
                title = build.title,
                plan = requireNotNull(build.planSnapshot),
                buildNotes = build.buildNotes,
                verificationInstructions = build.verificationInstructions,
                buildProfile = build.profile,
                verificationProfile = verification.profile,
                includeScratchpadInBuild = build.includeScratchpad,
                includeScratchpadInVerification = verification.includeScratchpad,
                maxBudgetUsd = build.maxBudgetUsd,
                buildTaskId = build.id,
                reviewEnabled = enabled,
                reviewInstructions = build.reviewInstructions.ifBlank { "Review the risky paths" },
                reviewProfile = review?.profile ?: reviewProfile(),
                includeScratchpadInReview = review?.includeScratchpad ?: false,
            ),
        )
    }

    private fun specProfile() = ProjectAgentProfile(
        agent = AgentKind.Codex,
        model = "gpt-5.6-sol",
        autonomy = AgentAutonomy.ReadOnly,
        sandboxMode = AgentSandboxMode.ReadOnly,
    )

    private fun buildProfile(useWorktree: Boolean) = ProjectAgentProfile(
        agent = AgentKind.Codex,
        model = "gpt-5.6-terra",
        autonomy = AgentAutonomy.Standard,
        sandboxMode = AgentSandboxMode.WorkspaceWrite,
        useWorktree = useWorktree,
    )

    private fun verifyProfile() = ProjectAgentProfile(
        agent = AgentKind.Codex,
        model = "gpt-5.6-luna",
        autonomy = AgentAutonomy.ReadOnly,
        sandboxMode = AgentSandboxMode.ReadOnly,
    )

    private fun reviewProfile() = ProjectAgentProfile(
        agent = AgentKind.Codex,
        model = "gpt-5.6-orbit",
        autonomy = AgentAutonomy.Standard,
        sandboxMode = AgentSandboxMode.WorkspaceWrite,
    )
}

private data class WorkflowHarness(
    val service: DesktopAgentRunService,
    val store: DesktopAgentTaskStore,
    val projectDir: File,
)

private suspend fun withHarness(
    adapter: WorkflowAdapter,
    gitRepo: Boolean = false,
    actionConfig: MutableActionConfig? = null,
    projectSetup: (File) -> Unit = {},
    block: suspend (WorkflowHarness) -> Unit,
) {
    val root = File.createTempFile("andy-workflow", null).also { it.delete(); it.mkdirs() }
    val projectDir = File(root, "project").apply { mkdirs() }
    if (gitRepo) initializeGitRepository(projectDir)
    projectSetup(projectDir)
    val config = actionConfig ?: MutableActionConfig(
        ActionsConfig(projects = listOf(ActionProject("project-1", "Test project", projectDir.absolutePath))),
    )
    val store = DesktopAgentTaskStore(File(root, "agents.db"))
    // Override every AgentKind to the shell stub so AgentCliLocator.locateAll()
    // never runs a login-shell PATH scan or `--version` probes against real CLIs
    // (each harness constructs a DesktopAgentRunService that refreshCliStatuses on init).
    store.save(
        AgentStoreState(
            binaryOverrides = harnessBinaryOverrides(),
            providerDefaults = harnessTerminalProviderDefaults(),
        ),
    )
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    var service: DesktopAgentRunService? = null
    try {
        service = DesktopAgentRunService(
            scope = scope,
            store = store,
            locator = AgentCliLocator(),
            adapters = mapOf(adapter.kind to adapter),
            worktrees = WorktreeManager(File(root, "worktrees")),
            mcp = WorkflowFakeMcp,
            workspaceStore = WorkflowWorkspaceStore,
            actionConfig = config,
            enableProbes = false,
            // Fast-exiting shell "agents" race the tmux-attach path; run them in-process.
            terminalMode = AgentTerminalMode.DirectPty,
            // Keep artifact detection tight so multi-stage workflows don't wait on the
            // production 350ms poll / 3-minute grace window between stage handoffs.
            artifactPollIntervalMs = WORKFLOW_ARTIFACT_POLL_MS,
            artifactWaitMs = WORKFLOW_ARTIFACT_WAIT_MS,
        )
        service.ensureProject("project-1")
        block(WorkflowHarness(service, store, projectDir))
    } finally {
        runCatching { service?.close() }
        scope.cancel()
        root.deleteRecursively()
    }
}

private class WorkflowAdapter(
    private val verificationOutcomes: ArrayDeque<String> = ArrayDeque(),
    private val reviewOutcomes: ArrayDeque<String> = ArrayDeque(),
    private val reportedCostUsd: Double? = null,
    override val kind: AgentKind = AgentKind.Codex,
    private val failStage: ProjectWorkflowStage? = null,
    private val stageDelayMillis: Long = 0,
    private val buildKeepAliveSeconds: Int = 0,
    private val reviewWritesFile: Boolean = false,
) : AgentCliAdapter {
    val launched = Collections.synchronizedList(mutableListOf<AgentTask>())

    override fun buildInteractiveCommand(binary: String, task: AgentTask, mcpUrl: String?): List<String> {
        launched += task
        return if (isWindows()) {
            if (stageDelayMillis == 0L && task.workflowStage != failStage) {
                writeWorkflowArtifacts(task)
            }
            listOf(binary, "/d", "/c", windowsCommand(task))
        } else {
            if (reviewWritesFile && task.workflowStage == ProjectWorkflowStage.Review) {
                task.cwd?.let { File(it, "review-edit.txt").writeText("reviewed change\n") }
            }
            // Pre-write when the stage completes immediately so the artifact watcher does
            // not wait on shell I/O. Delayed stages keep writing after sleep so stop/pause
            // tests can still observe a live run.
            if (stageDelayMillis == 0L && task.workflowStage != failStage) {
                writeWorkflowArtifacts(task)
            }
            listOf(binary, "-c", unixCommand(task))
        }
    }

    override fun buildInteractiveResumeCommand(
        binary: String,
        task: AgentTask,
        mcpUrl: String?,
        followUp: String?,
        followUpImagePaths: List<String>,
    ): List<String>? = null

    override fun interactiveResumeCommand(binary: String, task: AgentTask): String = shellQuote(binary)

    private fun artifactDir(task: AgentTask): String =
        AgentWorkflowArtifacts.dirFor(task.cwd?.let(::File), task.id).absolutePath

    private fun reviewOutcomeKey(task: AgentTask): String = when (task.workflowStage) {
        ProjectWorkflowStage.Review ->
            if (reviewOutcomes.isEmpty()) "approved" else reviewOutcomes.removeFirst()
        else -> "approved"
    }

    private fun verificationOutcomeKey(task: AgentTask): String =
        if (verificationOutcomes.isEmpty()) "passed" else verificationOutcomes.removeFirst()

    private fun unixCommand(task: AgentTask): String = buildString {
        if (task.workflowStage == failStage) {
            append("exit 7")
            return@buildString
        }
        if (stageDelayMillis > 0) append("sleep ").append(stageDelayMillis / 1_000.0).append("; ")
        when (task.workflowStage) {
            ProjectWorkflowStage.Spec -> {
                // Already on disk when stageDelayMillis == 0; delayed stages write after sleep.
                if (stageDelayMillis > 0) append(writeArtifact(task, "plan.md", specPlanText()))
            }
            ProjectWorkflowStage.Build -> {
                if (buildKeepAliveSeconds > 0) append("sleep ").append(buildKeepAliveSeconds)
            }
            ProjectWorkflowStage.Review -> {
                if (stageDelayMillis > 0) {
                    reviewJson(reviewOutcomeKey(task))?.let { append(writeArtifact(task, "review.json", it)) }
                }
            }
            ProjectWorkflowStage.Verification -> {
                if (stageDelayMillis > 0) {
                    verificationJson(verificationOutcomeKey(task))?.let {
                        append(writeArtifact(task, "verification.json", it))
                    }
                }
            }
            null -> Unit
        }
    }.ifBlank { "true" }

    private fun windowsCommand(task: AgentTask): String = buildString {
        if (task.workflowStage == failStage) {
            append("exit /b 7")
            return@buildString
        }
        if (stageDelayMillis > 0) {
            append("powershell -NoProfile -Command \"Start-Sleep -Milliseconds $stageDelayMillis\" & ")
        }
        when (task.workflowStage) {
            ProjectWorkflowStage.Spec -> {
                if (stageDelayMillis > 0) append(windowsWriteArtifact(task, "plan.md", specPlanText()))
            }
            ProjectWorkflowStage.Build -> {
                if (buildKeepAliveSeconds > 0) {
                    append("timeout /t ").append(buildKeepAliveSeconds).append(" /nobreak >nul")
                } else {
                    append("exit /b 0")
                }
            }
            ProjectWorkflowStage.Review -> {
                if (stageDelayMillis > 0) {
                    reviewJson(reviewOutcomeKey(task))?.let { append(windowsWriteArtifact(task, "review.json", it)) }
                }
                append("exit /b 0")
            }
            ProjectWorkflowStage.Verification -> {
                if (stageDelayMillis > 0) {
                    verificationJson(verificationOutcomeKey(task))?.let {
                        append(windowsWriteArtifact(task, "verification.json", it))
                    }
                }
                append("exit /b 0")
            }
            else -> append("exit /b 0")
        }
    }

    private fun windowsWriteArtifact(task: AgentTask, name: String, content: String): String {
        val file = File(artifactDir(task), name)
        val dir = file.parentFile.absolutePath.replace("'", "''")
        val path = file.absolutePath.replace("'", "''")
        val encoded = java.util.Base64.getEncoder().encodeToString(content.toByteArray(Charsets.UTF_8))
        return buildString {
            append("powershell -NoProfile -Command \"")
            append("New-Item -ItemType Directory -Force -Path '$dir' | Out-Null; ")
            append("[IO.File]::WriteAllBytes('$path', [Convert]::FromBase64String('$encoded'))")
            append("\" & ")
        }
    }

    private fun writeWorkflowArtifacts(task: AgentTask) {
        if (task.workflowStage == failStage) return
        when (task.workflowStage) {
            ProjectWorkflowStage.Spec -> writeArtifactFile(task, "plan.md", specPlanText())
            ProjectWorkflowStage.Review -> {
                if (reviewWritesFile) {
                    task.cwd?.let { File(it, "review-edit.txt").writeText("reviewed change\n") }
                }
                reviewJson(reviewOutcomeKey(task))?.let { writeArtifactFile(task, "review.json", it) }
            }
            ProjectWorkflowStage.Verification -> {
                verificationJson(verificationOutcomeKey(task))?.let { writeArtifactFile(task, "verification.json", it) }
            }
            else -> Unit
        }
    }

    private fun writeArtifactFile(task: AgentTask, name: String, content: String) {
        val dir = File(artifactDir(task))
        dir.mkdirs()
        File(dir, name).writeText(content)
    }

    private fun writeArtifact(task: AgentTask, name: String, content: String): String {
        val dir = artifactDir(task)
        return "mkdir -p ${shellQuote(dir)} && printf %s ${shellQuote(content)} > ${shellQuote("$dir/$name")}"
    }

    private fun specPlanText(): String =
        "1. Add typed workflow models\n2. Implement the guarded loop\n3. Verify it"

    private fun reviewJson(outcome: String): String? = when (outcome) {
        "approved" -> """{"status":"approved","summary":"Code matches the plan","findings":[]}"""
        "approved-warnings" ->
            """{"status":"approved","summary":"No blocking issues","findings":[{"severity":"warning","title":"Broader test coverage","details":"Add a stress case later","file":"src/Test.kt","line":12},{"severity":"nit","title":"Naming","details":"A local could be clearer"}]}"""
        "changes" ->
            """{"status":"changes_requested","summary":"A blocking issue remains","findings":[{"severity":"blocking","title":"Unsafe fallback","details":"The failure path bypasses validation","file":"src/Main.kt","line":42}]}"""
        "duplicate-leading", "duplicate" ->
            """{"status":"approved","summary":"Approved","findings":[]}"""
        "contradictory" ->
            """{"status":"approved","summary":"Contradictory","findings":[{"severity":"blocking","title":"Blocker","details":"This must block"}]}"""
        "trailing" ->
            """{"status":"approved","summary":"Looks good","findings":[]}""" + "\nThis makes the block non-terminal."
        "malformed" -> null
        else -> null
    }

    private fun verificationJson(outcome: String): String? = when (outcome) {
        "passed" ->
            """{"status":"passed","summary":"All checks passed","evidence":["compile passed","desktop tests passed"],"failures":[]}"""
        "failed" ->
            """{"status":"failed","summary":"A check failed","evidence":["Sources compiled"],"failures":["desktop test failed"]}"""
        "duplicate", "duplicate-leading" ->
            """{"status":"failed","summary":"First","evidence":[],"failures":["one"]}"""
        "contradictory" ->
            """{"status":"passed","summary":"Contradictory","evidence":["a check ran"],"failures":["it failed"]}"""
        "trailing" ->
            """{"status":"passed","summary":"Passed","evidence":["tests passed"],"failures":[]}""" + "\nThis text makes the block non-terminal."
        "malformed" -> null
        else -> null
    }
}

private fun isWindows(): Boolean = System.getProperty("os.name").contains("windows", ignoreCase = true)

/** Fast artifact poll for multi-stage workflow harnesses (production default is 350ms). */
private const val WORKFLOW_ARTIFACT_POLL_MS = 20L

/** Missing review/verify JSON should fail into NeedsAttention quickly in tests (prod: 3 min). */
private val WORKFLOW_ARTIFACT_WAIT_MS = harnessTimeoutMillis(500, 2_000, 3_000)

private class MutableActionConfig(var value: ActionsConfig) : ActionConfigStore {
    override suspend fun load(): ActionsConfig = value
    override suspend fun save(config: ActionsConfig) { value = config }
}

private object WorkflowFakeMcp : McpServerService {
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

private object WorkflowWorkspaceStore : WorkspaceStore {
    override suspend fun load(): WorkspaceState = WorkspaceState()
    override suspend fun save(state: WorkspaceState) = Unit
}

private suspend fun await(
    // Keep local waits tight so a stuck workflow fails in minutes, not half an hour of silence.
    timeoutMillis: Long = harnessTimeoutMillis(120_000, 600_000, 900_000),
    condition: () -> Boolean,
) {
    withTimeout(timeoutMillis) {
        while (!condition()) delay(20)
    }
}

private suspend fun <T> awaitValue(
    timeoutMillis: Long = harnessTimeoutMillis(120_000, 600_000, 900_000),
    supplier: () -> T?,
): T {
    var result: T? = null
    withTimeout(timeoutMillis) {
        while (true) {
            result = supplier()
            if (result != null) return@withTimeout
            delay(20)
        }
    }
    return result!!
}

/**
 * Wait until [DesktopAgentRunService.tasks] stops changing, then return the settled size.
 * Reaching a workflow state (e.g. NeedsAttention) can slightly precede the final task-list
 * bookkeeping, so capturing a "current count" the instant an [await] resolves raced that
 * trailing write on slow CI. This yields a baseline only once the count has held steady.
 */
private suspend fun awaitStableTaskCount(service: DesktopAgentRunService): Int {
    val stableForMillis = harnessTimeoutMillis(150, 400, 600)
    val deadline = System.currentTimeMillis() + harnessTimeoutMillis(10_000, 30_000, 45_000)
    var last = service.tasks.value.size
    var stableSince = System.currentTimeMillis()
    while (System.currentTimeMillis() < deadline) {
        delay(20)
        val current = service.tasks.value.size
        if (current != last) {
            last = current
            stableSince = System.currentTimeMillis()
        } else if (System.currentTimeMillis() - stableSince >= stableForMillis) {
            return last
        }
    }
    return service.tasks.value.size
}

/**
 * Assert [sample] stays equal to [expected] for a settle window, failing the instant it
 * diverges. Replaces the racy "sleep a fixed 100ms then check once" negative assertions: it
 * gives the workflow a generous window to (wrongly) act while catching any divergence the
 * moment it happens, independent of how slow the runner is.
 */
private suspend fun <T> assertStaysAt(
    expected: T,
    message: String,
    settleMillis: Long = harnessTimeoutMillis(200, 2_000, 3_000),
    sample: () -> T,
) {
    val deadline = System.currentTimeMillis() + settleMillis
    do {
        assertEquals(expected, sample(), message)
        delay(20)
    } while (System.currentTimeMillis() < deadline)
}

private fun initializeGitRepository(directory: File) {
    fun git(vararg args: String) {
        val process = ProcessBuilder(listOf("git", "-C", directory.absolutePath) + args).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        check(process.waitFor() == 0) { output }
    }
    git("init")
    git("config", "user.email", "andy-tests@example.test")
    git("config", "user.name", "Andy Tests")
    File(directory, "README.md").writeText("test repository\n")
    git("add", "README.md")
    git("commit", "-m", "initial")
}
