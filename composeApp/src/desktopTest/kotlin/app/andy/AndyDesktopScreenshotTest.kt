package app.andy

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.andy.ui.screenshots.AndyScreenshotApp
import app.andy.ui.screenshots.AndyScreenshotScenario
import com.github.takahirom.roborazzi.RoborazziOptions
import io.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assume.assumeTrue
import kotlin.test.Test

class AndyDesktopScreenshotTest {
    // Sub-pixel antialiasing on CI runners can flip a few pixels against freshly
    // recorded baselines. Keep the threshold tight so real UI changes still fail.
    private val screenshotOptions = RoborazziOptions(
        compareOptions = RoborazziOptions.CompareOptions(changeThreshold = 0.0005f),
    )
    private val routeScenarios = listOf(
        AndyScreenshotScenario.DevicesPopulated,
        AndyScreenshotScenario.CatalogImages,
        AndyScreenshotScenario.LiveMirror,
        AndyScreenshotScenario.AppsDetails,
        AndyScreenshotScenario.LogcatStream,
        AndyScreenshotScenario.IntentsDraft,
        AndyScreenshotScenario.DeviceFiles,
        AndyScreenshotScenario.SharedPreferences,
        AndyScreenshotScenario.AppDatabase,
        AndyScreenshotScenario.ComputerFiles,
        AndyScreenshotScenario.NetworkCapture,
    )

    private val workspaceScenarios = listOf(
        AndyScreenshotScenario.AgentsCompletedDiff,
        AndyScreenshotScenario.AgentsTimeline,
        AndyScreenshotScenario.SnapshotsPopulated,
        AndyScreenshotScenario.ControlsHardware,
        AndyScreenshotScenario.PerformanceSamples,
        AndyScreenshotScenario.TracingPerfetto,
        AndyScreenshotScenario.DesignOverlay,
        AndyScreenshotScenario.InspectorHierarchy,
        AndyScreenshotScenario.BugsReplay,
        AndyScreenshotScenario.RecordingsExport,
        AndyScreenshotScenario.SettingsMcp,
        AndyScreenshotScenario.SettingsNetworkAccess,
        AndyScreenshotScenario.MirrorPopOut,
    )

    @OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
    @Test
    fun desktopDeviceAndNetworkSurfaces() = capture(routeScenarios)

    @OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
    @Test
    fun desktopWorkspaceAndDiagnosticsSurfaces() = capture(workspaceScenarios)

    @OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
    @Test
    fun desktopProjectWorkflowList() = capture(listOf(AndyScreenshotScenario.ProjectsWorkflows))

    @OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
    @Test
    fun desktopProjectSpecDetail() = capture(listOf(AndyScreenshotScenario.ProjectsSpecDetail))

    @OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
    @Test
    fun desktopProjectBuildDetail() = capture(listOf(AndyScreenshotScenario.ProjectsBuildDetail))

    @OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
    @Test
    fun desktopProjectVerificationDetail() = capture(listOf(AndyScreenshotScenario.ProjectsVerification))

    @OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
    @Test
    fun desktopProjectBlockingReviewDetail() = capture(listOf(AndyScreenshotScenario.ProjectsReviewBlocking))

    @OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
    @Test
    fun desktopProjectDisabledReviewDetail() = capture(listOf(AndyScreenshotScenario.ProjectsReviewDisabled))

    @OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
    @Test
    fun desktopProjectProfiles() = capture(listOf(AndyScreenshotScenario.ProjectsProfiles))

    @OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
    @Test
    fun desktopProjectNewSpec() = capture(listOf(AndyScreenshotScenario.ProjectsNewSpec))

    @OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
    @Test
    fun desktopProjectNewBuild() = capture(listOf(AndyScreenshotScenario.ProjectsNewBuild))

    @OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
    @Test
    fun desktopProjectRunbook() = capture(listOf(AndyScreenshotScenario.ProjectsRunbook))

    @OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
    @Test
    fun desktopProjectSessions() = capture(listOf(AndyScreenshotScenario.ProjectsSessions))

    @OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
    @Test
    fun desktopProjectScratchpad() = capture(listOf(AndyScreenshotScenario.ProjectsScratchpad))

    @OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
    @Test
    fun desktopProjectScratchpadEditor() = capture(listOf(AndyScreenshotScenario.ProjectsScratchpadEditor))

    @OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
    @Test
    fun desktopProjectKanbanBoard() = capture(listOf(AndyScreenshotScenario.ProjectsKanbanBoard))

    @OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
    @Test
    fun desktopProjectAutomations() = capture(listOf(AndyScreenshotScenario.ProjectsAutomations))

    @OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
    @Test
    fun desktopHostPanelRemoteConnected() = capture(listOf(AndyScreenshotScenario.HostRemoteConnected))

    @OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
    private fun capture(scenarios: List<AndyScreenshotScenario>) {
        assumeTrue(
            "Desktop screenshot baselines are macOS-only; record/verify on macOS",
            System.getProperty("os.name").contains("mac", ignoreCase = true),
        )
        val previousRenderer = System.getProperty("andy.screenshot.renderer")
        System.setProperty("andy.screenshot.renderer", "compose")
        try {
            runDesktopComposeUiTest(width = 1365, height = 900) {
                scenarios.forEach { scenario ->
                    var redrawTick by mutableStateOf(0)
                    setContent {
                        Box(
                            Modifier.size(1365.dp, 900.dp).drawWithContent {
                                redrawTick
                                drawContent()
                            },
                        ) {
                            AndyScreenshotApp(scenario, ScreenshotServices.create(scenario))
                        }
                    }
                    waitForIdle()
                    when (scenario) {
                        AndyScreenshotScenario.ProjectsProfiles -> {
                            if (onAllNodesWithContentDescription("Open project navigation").fetchSemanticsNodes().isNotEmpty()) {
                                onNodeWithContentDescription("Open project navigation").performClick()
                                waitForIdle()
                            }
                            onNodeWithText("Tasks").performClick()
                            waitForIdle()
                            onNodeWithText("Profiles").performClick()
                            waitForIdle()
                        }
                        AndyScreenshotScenario.ProjectsNewBuild -> {
                            if (onAllNodesWithContentDescription("Open project navigation").fetchSemanticsNodes().isNotEmpty()) {
                                onNodeWithContentDescription("Open project navigation").performClick()
                                waitForIdle()
                            }
                            onNodeWithText("Tasks").performClick()
                            waitForIdle()
                            onNodeWithText("New build").performClick()
                            waitForIdle()
                        }
                        AndyScreenshotScenario.ProjectsNewSpec -> {
                            if (onAllNodesWithContentDescription("Open project navigation").fetchSemanticsNodes().isNotEmpty()) {
                                onNodeWithContentDescription("Open project navigation").performClick()
                                waitForIdle()
                            }
                            onNodeWithText("Tasks").performClick()
                            waitForIdle()
                            onNodeWithText("New spec").performClick()
                            waitForIdle()
                            onNodeWithTag("spec-title-field").performTextInput("Postal code edge cases")
                            onNodeWithTag("spec-brief-field").performTextInput(
                                "Plan validation for blank, international, and partial postal codes before the next build pair.",
                            )
                            waitForIdle()
                            onNodeWithText("Include scratchpad").performClick()
                            waitForIdle()
                        }
                        AndyScreenshotScenario.ProjectsScratchpad,
                        AndyScreenshotScenario.ProjectsScratchpadEditor -> {
                            // Project detail + markdown preview can lag waitForIdle on busy CI.
                            // Wait on the scratchpad chrome (not the project path — toolbar no longer shows it).
                            waitUntil(timeoutMillis = 15_000) {
                                onAllNodesWithText("Project scratchpad")
                                    .fetchSemanticsNodes()
                                    .isNotEmpty()
                            }
                            if (scenario == AndyScreenshotScenario.ProjectsScratchpadEditor) {
                                onNodeWithText("Edit").performClick()
                                waitForIdle()
                            }
                        }
                        AndyScreenshotScenario.RecordingsExport -> {
                            waitUntil(timeoutMillis = 15_000) {
                                onAllNodesWithText("Export…").fetchSemanticsNodes().isNotEmpty()
                            }
                            onNodeWithText("Export…").performClick()
                            waitForIdle()
                        }
                        AndyScreenshotScenario.ProjectsKanbanBoard -> {
                            if (onAllNodesWithContentDescription("Open project navigation").fetchSemanticsNodes().isNotEmpty()) {
                                onNodeWithContentDescription("Open project navigation").performClick()
                                waitForIdle()
                            }
                            onNodeWithText("Kanban").performClick()
                            waitForIdle()
                        }
                        AndyScreenshotScenario.ProjectsAutomations -> {
                            waitUntil(timeoutMillis = 15_000) {
                                onAllNodesWithText("No automations yet")
                                    .fetchSemanticsNodes()
                                    .isNotEmpty()
                            }
                        }
                        AndyScreenshotScenario.HostRemoteConnected -> {
                            // Host panel starts folded; open it so the connected card is captured.
                            onNodeWithText("Host").performClick()
                            waitForIdle()
                            // Expanding shifts rows under the cursor — park it off the panel so
                            // the baseline records rest state, not a hover fill.
                            onRoot().performMouseInput { moveTo(Offset(1100f, 700f)) }
                            waitForIdle()
                        }
                        AndyScreenshotScenario.AgentsTimeline -> {
                            waitUntil(timeoutMillis = 15_000) {
                                onAllNodesWithTag("chat-timeline-view").fetchSemanticsNodes().isNotEmpty()
                            }
                        }
                        AndyScreenshotScenario.TracingPerfetto -> {
                            // Quick-start cards fill the left pane; scroll so the seeded
                            // user config row is inside the capture viewport.
                            onNodeWithText("checkout-focus").performScrollTo()
                            waitForIdle()
                        }
                        AndyScreenshotScenario.SettingsMcp,
                        AndyScreenshotScenario.SettingsNetworkAccess,
                        -> {
                            onNodeWithText("MCP").performClick()
                            waitForIdle()
                            if (scenario == AndyScreenshotScenario.SettingsNetworkAccess) {
                                waitUntil(timeoutMillis = 10_000) {
                                    onAllNodesWithText("Network Access")
                                        .fetchSemanticsNodes()
                                        .isNotEmpty()
                                }
                                onNodeWithText("Network Access").performScrollTo()
                                waitForIdle()
                            }
                        }
                        else -> Unit
                    }
                    runOnUiThread { redrawTick++ }
                    waitForIdle()
                    val captureTarget = when (scenario) {
                        AndyScreenshotScenario.MirrorPopOut,
                        AndyScreenshotScenario.AgentsTimeline,
                        -> onRoot()
                        AndyScreenshotScenario.ProjectsSpecDetail,
                        AndyScreenshotScenario.ProjectsBuildDetail,
                        AndyScreenshotScenario.ProjectsVerification,
                        AndyScreenshotScenario.ProjectsReviewBlocking,
                        AndyScreenshotScenario.ProjectsReviewDisabled,
                        -> onNodeWithTag("project-task-dock")
                        else -> onNode(isRoot() and hasAnyDescendant(hasText("Devices")))
                    }
                    captureTarget.captureRoboImage(
                        filePath = "../src/screenshotTest/roborazzi/macos/${scenario.fileName}",
                        roborazziOptions = screenshotOptions,
                    )
                }
            }
        } finally {
            if (previousRenderer == null) System.clearProperty("andy.screenshot.renderer")
            else System.setProperty("andy.screenshot.renderer", previousRenderer)
        }
    }
}
