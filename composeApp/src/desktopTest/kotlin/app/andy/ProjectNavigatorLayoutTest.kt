package app.andy

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import app.andy.ui.screenshots.AndyScreenshotApp
import app.andy.ui.screenshots.AndyScreenshotScenario
import kotlin.test.Test
import kotlin.test.assertTrue

class ProjectNavigatorLayoutTest {
    @OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
    @Test
    fun wideWorkspacePlacesNavigatorBesideChatWithoutOverlap() =
        assertNavigatorClearsChat(width = 1365, height = 900, stacked = false)

    @OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
    @Test
    fun narrowWorkspaceStacksNavigatorAboveChatWithoutOverlap() =
        assertNavigatorClearsChat(width = 1024, height = 768, stacked = true)

    @OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
    @Test
    fun collapsedNavigatorPillClearsChat() {
        runDesktopComposeUiTest(width = 1365, height = 900) {
            setContent {
                Box(Modifier.size(1365.dp, 900.dp)) {
                    AndyScreenshotApp(
                        AndyScreenshotScenario.ProjectsSessions,
                        ScreenshotServices.create(AndyScreenshotScenario.ProjectsSessions),
                    )
                }
            }
            waitUntil(timeoutMillis = 15_000) {
                onAllNodesWithTag("project-navigator-panel").fetchSemanticsNodes().isNotEmpty() &&
                    onAllNodesWithTag("project-chat-content").fetchSemanticsNodes().isNotEmpty()
            }
            waitForIdle()

            onNodeWithContentDescription("Minimize project navigation").performClick()
            waitForIdle()

            val pill = onNodeWithTag("project-navigator-pill").getUnclippedBoundsInRoot()
            val chat = onNodeWithTag("project-chat-content").getUnclippedBoundsInRoot()
            assertTrue(
                pill.bottom.value <= chat.top.value + 0.5f,
                "expected collapsed navigator bottom ${pill.bottom} above chat top ${chat.top}",
            )
        }
    }

    @OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
    private fun assertNavigatorClearsChat(width: Int, height: Int, stacked: Boolean) {
        runDesktopComposeUiTest(width = width, height = height) {
            setContent {
                Box(Modifier.size(width.dp, height.dp)) {
                    AndyScreenshotApp(
                        AndyScreenshotScenario.ProjectsSessions,
                        ScreenshotServices.create(AndyScreenshotScenario.ProjectsSessions),
                    )
                }
            }
            waitUntil(timeoutMillis = 15_000) {
                onAllNodesWithTag("project-navigator-panel").fetchSemanticsNodes().isNotEmpty() &&
                    onAllNodesWithTag("project-chat-content").fetchSemanticsNodes().isNotEmpty()
            }
            waitForIdle()

            val panel = onNodeWithTag("project-navigator-panel").getUnclippedBoundsInRoot()
            val chat = onNodeWithTag("project-chat-content").getUnclippedBoundsInRoot()
            if (stacked) {
                assertTrue(
                    panel.bottom.value <= chat.top.value + 0.5f,
                    "expected stacked navigator bottom ${panel.bottom} above chat top ${chat.top}",
                )
            } else {
                assertTrue(
                    panel.left.value >= chat.right.value - 0.5f,
                    "expected navigator left ${panel.left} right of chat right ${chat.right}",
                )
            }
        }
    }
}
