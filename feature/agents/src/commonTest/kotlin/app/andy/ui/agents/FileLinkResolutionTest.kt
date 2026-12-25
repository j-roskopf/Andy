package app.andy.ui.agents

import app.andy.model.HostFileDocument
import app.andy.model.HostFileEntry
import app.andy.model.HostFileInspection
import app.andy.model.HostFileSaveResult
import app.andy.model.HostIndexStatus
import app.andy.model.HostSearchMatchKind
import app.andy.model.HostSearchMode
import app.andy.model.HostSearchResult
import app.andy.service.CommandResult
import app.andy.service.HostFileService
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class FileLinkResolutionTest {
    @Test
    fun extractsFileUrisPercentEncodingWindowsPathsAndLineSuffixes() {
        assertEquals(
            listOf("/Users/joer/My File.png"),
            extractFileLinkPaths("file:///Users/joer/My%20File.png"),
        )
        assertEquals(
            listOf("/Users/joer/Code/Main.kt"),
            extractFileLinkPaths("file:///Users/joer/Code/Main.kt#L10-L20"),
        )
        assertEquals(
            listOf("C:/Users/joer/My Report.pdf"),
            extractFileLinkPaths("file:///C:/Users/joer/My%20Report.pdf#page=2"),
        )
        assertEquals(
            listOf("//server/share/My Report.pdf"),
            extractFileLinkPaths("file://server/share/My%20Report.pdf"),
        )
        assertEquals(
            listOf("src/Main.kt:42", "src/Main.kt"),
            extractFileLinkPaths("src/Main.kt:42"),
        )
        assertEquals(
            listOf("docs/My%20Spec.pdf", "docs/My Spec.pdf"),
            extractFileLinkPaths("docs/My%20Spec.pdf"),
        )
        assertEquals(emptyList(), extractFileLinkPaths("   "))
        assertEquals(emptyList(), extractFileLinkPaths("#heading"))
    }

    @Test
    fun opensTextFileLinksInViewer() = runTest {
        val fake = FakeHostFileService(
            inspections = mapOf(
                "/repo/src/Main.kt" to HostFileInspection.Text("/repo/src/Main.kt"),
            ),
            documents = mapOf(
                "/repo/src/Main.kt" to HostFileDocument(
                    path = "/repo/src/Main.kt",
                    content = "fun main() {}",
                    modifiedMillis = 1L,
                    sizeBytes = 13L,
                    languageHint = "kotlin",
                ),
            ),
        )

        val resolution = resolveFileLink(fake, listOf("/repo"), "src/Main.kt#L1")
        val open = assertIs<FileLinkResolution.OpenInViewer>(resolution)
        assertEquals("/repo/src/Main.kt", open.state.document?.path)
        assertEquals("fun main() {}", open.state.document?.content)
        assertEquals(listOf("/repo/src/Main.kt"), fake.readPaths)
    }

    @Test
    fun revealsNonTextFilesAndDirectoriesWithoutReadingBytes() = runTest {
        val fake = FakeHostFileService(
            inspections = mapOf(
                "/repo/build/My Screenshot.png" to HostFileInspection.NonText("/repo/build/My Screenshot.png"),
                "/repo/build/outputs" to HostFileInspection.Directory("/repo/build/outputs"),
            ),
        )

        val pngResolution = resolveFileLink(fake, listOf("/repo"), "file:///repo/build/My%20Screenshot.png")
        val pngReveal = assertIs<FileLinkResolution.RevealExternally>(pngResolution)
        assertEquals("/repo/build/My Screenshot.png", pngReveal.path)

        val dirResolution = resolveFileLink(fake, listOf("/repo"), "build/outputs")
        val dirReveal = assertIs<FileLinkResolution.RevealExternally>(dirResolution)
        assertEquals("/repo/build/outputs", dirReveal.path)

        assertEquals(emptyList(), fake.readPaths)
    }

    @Test
    fun fallsBackToIndexSearchAndRevealsIndexedNonTextFiles() = runTest {
        val fake = FakeHostFileService(
            inspections = mapOf(
                "/repo/nested/diagrams/architecture.pdf" to HostFileInspection.NonText("/repo/nested/diagrams/architecture.pdf"),
            ),
            searchResults = listOf(
                HostSearchResult(
                    path = "/repo/nested/diagrams/architecture.pdf",
                    root = "/repo",
                    kind = HostSearchMatchKind.FileName,
                ),
            ),
        )

        val resolution = resolveFileLink(fake, listOf("/repo"), "architecture.pdf")
        val reveal = assertIs<FileLinkResolution.RevealExternally>(resolution)
        assertEquals("/repo/nested/diagrams/architecture.pdf", reveal.path)
        assertEquals(emptyList(), fake.readPaths)
    }

    @Test
    fun returnsErrorWhenFileCannotBeFound() = runTest {
        val fake = FakeHostFileService()
        val resolution = resolveFileLink(fake, listOf("/repo"), "missing.bin")
        val error = assertIs<FileLinkResolution.Error>(resolution)
        assertEquals("Could not find \"missing.bin\" in this task's project.", error.state.error)
    }

    private class FakeHostFileService(
        private val inspections: Map<String, HostFileInspection> = emptyMap(),
        private val documents: Map<String, HostFileDocument> = emptyMap(),
        private val searchResults: List<HostSearchResult> = emptyList(),
    ) : HostFileService {
        val readPaths = mutableListOf<String>()

        override suspend fun list(path: String): List<HostFileEntry> = emptyList()

        override suspend fun inspect(path: String): HostFileInspection =
            inspections[path] ?: HostFileInspection.Missing

        override suspend fun read(path: String): HostFileDocument {
            readPaths += path
            return documents[path] ?: error("Unexpected read for $path")
        }

        override suspend fun save(path: String, content: String, expectedModifiedMillis: Long): HostFileSaveResult =
            HostFileSaveResult.Saved(expectedModifiedMillis)

        override suspend fun indexStatus(root: String): HostIndexStatus =
            HostIndexStatus(root, 0, 0, false, "", 0)

        override fun indexRoot(root: String): Flow<HostIndexStatus> =
            flowOf(HostIndexStatus(root, 0, 0, false, "", 0))

        override suspend fun search(
            query: String,
            mode: HostSearchMode,
            roots: List<String>,
            limit: Int,
        ): List<HostSearchResult> = searchResults

        override suspend fun revealInFileManager(path: String): CommandResult = CommandResult.success(path)
    }
}
