package app.andy.ui.agents

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import app.andy.ui.components.LocalOnOpenFileLink
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class FileLinkProviderTest {
    @Test
    fun switchingTaskUsesTheCurrentFileLinkHandler() = runDesktopComposeUiTest(width = 400, height = 200) {
        var selectedTask by mutableStateOf("first")
        val opened = mutableListOf<String>()

        setContent {
            val taskId = selectedTask
            // Mirrors AgentTaskDetail.openFileLink's default parameter, which produces an
            // AdaptedFunctionReference whose equals ignores the captured task state.
            fun openFileLink(uri: String, title: String = "Code"): Boolean {
                opened += "$taskId:$uri:$title"
                return true
            }
            ProvideOnOpenFileLink(handler = ::openFileLink) {
                val onOpenFileLink = LocalOnOpenFileLink.current
                Box(
                    Modifier
                        .fillMaxSize()
                        .testTag("file-link")
                        .clickable { onOpenFileLink("src/Main.kt") },
                )
            }
        }
        waitForIdle()
        onNodeWithTag("file-link").performClick()
        waitForIdle()
        assertEquals(listOf("first:src/Main.kt:Code"), opened)

        runOnUiThread { selectedTask = "second" }
        waitForIdle()
        onNodeWithTag("file-link").performClick()
        waitForIdle()
        assertEquals(
            listOf("first:src/Main.kt:Code", "second:src/Main.kt:Code"),
            opened,
        )
    }
}
