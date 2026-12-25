package app.andy.desktop.service

import app.andy.desktop.test.OptInGates.harnessTimeoutMillis
import app.andy.model.HostFileInspection
import app.andy.model.HostFileSaveResult
import app.andy.model.HostSearchMatchKind
import app.andy.model.HostSearchMode
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class DesktopHostFileServiceTest {
    @Test
    fun indexesPersistsAndSearchesSavedRoot() = runBlocking {
        val root = createTempDirectory("andy-host-files-root").toFile()
        val indexDir = createTempDirectory("andy-host-files-index").toFile()
        root.resolve("src").mkdirs()
        root.resolve("src/Main.kt").writeText("fun main() {\n    println(\"needle value\")\n}\n")
        root.resolve("README.md").writeText("Andy editor notes\n")
        root.resolve("build/generated.txt").apply {
            parentFile.mkdirs()
            writeText("needle should be excluded")
        }

        val service = DesktopHostFileService(indexDir = indexDir)
        val status = withTimeout(5_000) {
            service.indexRoot(root.absolutePath).first { !it.indexing && it.indexedFiles >= 2 }
        }
        assertEquals(2, status.indexedFiles)

        val nameResults = service.search("main", HostSearchMode.FileName, listOf(root.absolutePath), 10)
        assertEquals("Main.kt", File(nameResults.single().path).name)

        val contentResults = service.search("needle", HostSearchMode.Content, listOf(root.absolutePath), 10)
        assertEquals(1, contentResults.size)
        assertEquals(HostSearchMatchKind.Content, contentResults.single().kind)
        assertTrue(contentResults.single().preview.contains("needle value"))

        val reloaded = DesktopHostFileService(indexDir = indexDir)
        val persistedResults = reloaded.search("Andy", HostSearchMode.Content, listOf(root.absolutePath), 10)
        assertEquals("README.md", File(persistedResults.single().path).name)
    }

    @Test
    fun saveDetectsExternalConflictAndUpdatesIndexAfterOverwrite() = runBlocking {
        val root = createTempDirectory("andy-host-save-root").toFile()
        val indexDir = createTempDirectory("andy-host-save-index").toFile()
        val file = root.resolve("notes.txt").apply { writeText("before") }
        val service = DesktopHostFileService(indexDir = indexDir)
        withTimeout(5_000) {
            service.indexRoot(root.absolutePath).first { !it.indexing && it.indexedFiles == 1 }
        }
        val document = service.read(file.absolutePath)

        Thread.sleep(5)
        file.writeText("outside")
        val conflict = service.save(file.absolutePath, "inside", document.modifiedMillis)
        assertIs<HostFileSaveResult.Conflict>(conflict)

        val saved = service.save(file.absolutePath, "inside searchable", 0L)
        assertIs<HostFileSaveResult.Saved>(saved)
        assertEquals("inside searchable", file.readText())

        val results = service.search("searchable", HostSearchMode.Content, listOf(root.absolutePath), 10)
        assertEquals(1, results.size)
        assertEquals(file.absolutePath, results.single().path)
    }

    @Test
    fun saveOnlyWritesRequestedPath() = runBlocking {
        val root = createTempDirectory("andy-host-save-target-root").toFile()
        val readme = root.resolve("README.md").apply { writeText("readme before") }
        val source = root.resolve("src/Main.kt").apply {
            parentFile.mkdirs()
            writeText("source before")
        }
        val service = DesktopHostFileService(indexDir = createTempDirectory("andy-host-save-target-index").toFile())
        val readmeDocument = service.read(readme.absolutePath)
        val result = service.save(readmeDocument.path, "readme after", readmeDocument.modifiedMillis)

        assertIs<HostFileSaveResult.Saved>(result)
        assertEquals("readme after", readme.readText())
        assertEquals("source before", source.readText())
    }

    @Test
    fun watcherRemovesDeletedDirectoryDescendantsFromIndex() = runBlocking {
        val root = createTempDirectory("andy-host-delete-root").toFile()
        val indexDir = createTempDirectory("andy-host-delete-index").toFile()
        val deletedDir = root.resolve("gone").apply { mkdirs() }
        deletedDir.resolve("stale.txt").writeText("stale searchable content")
        val service = DesktopHostFileService(indexDir = indexDir)
        val collector = launch { service.indexRoot(root.absolutePath).collect {} }
        try {
            withTimeout(harnessTimeoutMillis(5_000, 15_000)) {
                while (service.search("stale", HostSearchMode.Content, listOf(root.absolutePath), 10).isEmpty()) {
                    delay(50)
                }
            }
            // Allow async watchAsync() registration to finish before deleting.
            delay(harnessTimeoutMillis(500, 1_000))

            deletedDir.deleteRecursively()

            withTimeout(harnessTimeoutMillis(8_000, 20_000, 30_000)) {
                while (service.search("stale", HostSearchMode.Content, listOf(root.absolutePath), 10).isNotEmpty()) {
                    delay(50)
                }
            }
        } finally {
            collector.cancel()
        }
    }

    @Test
    fun watcherIndexesCreatesModifiesAndSkipsExcludedTrees() = runBlocking {
        val root = createTempDirectory("andy-host-watch-root").toFile()
        val indexDir = createTempDirectory("andy-host-watch-index").toFile()
        root.resolve("seed.txt").writeText("seed")
        val service = DesktopHostFileService(indexDir = indexDir)
        val collector = launch { service.indexRoot(root.absolutePath).collect {} }
        try {
            withTimeout(harnessTimeoutMillis(5_000, 15_000)) {
                while (service.search("seed", HostSearchMode.Content, listOf(root.absolutePath), 10).isEmpty()) {
                    delay(50)
                }
            }
            // Allow async watchAsync() registration to finish before creating files.
            delay(harnessTimeoutMillis(200, 500, 1_000))

            val nested = root.resolve("nested/deep").apply { mkdirs() }
            nested.resolve("fresh.kt").writeText("fun helloFresh() {}\n")
            withTimeout(harnessTimeoutMillis(8_000, 20_000, 30_000)) {
                while (service.search("helloFresh", HostSearchMode.Content, listOf(root.absolutePath), 10).isEmpty()) {
                    delay(50)
                }
            }

            nested.resolve("fresh.kt").writeText("fun helloFresh() { println(\"updatedNeedle\") }\n")
            withTimeout(harnessTimeoutMillis(8_000, 20_000, 30_000)) {
                while (service.search("updatedNeedle", HostSearchMode.Content, listOf(root.absolutePath), 10).isEmpty()) {
                    delay(50)
                }
            }

            listOf(".git", "node_modules", "build").forEach { excluded ->
                root.resolve(excluded).apply { mkdirs() }
                    .resolve("ignored.txt")
                    .writeText("excludedNeedle should not index")
            }
            delay(harnessTimeoutMillis(1_200, 2_000, 3_000))
            assertTrue(
                service.search("excludedNeedle", HostSearchMode.Content, listOf(root.absolutePath), 10).isEmpty(),
            )
        } finally {
            collector.cancel()
        }
    }

    @Test
    fun listsDirectoriesBeforeFiles() = runBlocking {
        val root = createTempDirectory("andy-host-list-root").toFile()
        root.resolve("z-file.txt").writeText("z")
        root.resolve("a-dir").mkdirs()

        val service = DesktopHostFileService(indexDir = createTempDirectory("andy-host-list-index").toFile())
        val rows = service.list(root.absolutePath)

        assertEquals(listOf("a-dir", "z-file.txt"), rows.map { it.name })
        assertTrue(rows.first().isDirectory)
    }

    @Test
    fun inspectClassifiesTextNonTextDirectoriesAndMissingPaths() = runBlocking {
        val root = createTempDirectory("andy-host-inspect-root").toFile()
        val service = DesktopHostFileService(indexDir = createTempDirectory("andy-host-inspect-index").toFile())

        val kotlinFile = root.resolve("Main.kt").apply { writeText("fun main() = println(\"hello — 世界 🚀\")\n") }
        val svgFile = root.resolve("icon.svg").apply { writeText("<svg xmlns=\"http://www.w3.org/2000/svg\"></svg>") }
        val emptyFile = root.resolve("empty.txt").apply { writeText("") }
        val scriptNoExt = root.resolve("run-tool").apply { writeText("#!/usr/bin/env bash\necho ok\n") }
        // Multi-byte UTF-8 character straddling the 8192-byte probe sample boundary
        val boundaryUtf8 = root.resolve("boundary.txt").apply {
            val prefix = "a".repeat(8_191)
            writeText(prefix + "🚀 trailing utf-8 text")
        }

        val pngFile = root.resolve("shot.png").apply {
            writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00))
        }
        val asciiHeaderPdf = root.resolve("report.pdf").apply {
            writeText("%PDF-1.7\n1 0 obj\n<< /Type /Catalog >>\nendobj\n")
        }
        val extensionlessPdf = root.resolve("document").apply {
            writeText("%PDF-1.7\n1 0 obj\n<< /Type /Catalog >>\nendobj\n")
        }
        val extensionlessBinary = root.resolve("compiled-bin").apply {
            writeBytes(byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(), 0x02, 0x01, 0x00, 0x00))
        }
        val invalidUtf8NoNull = root.resolve("rawblob").apply {
            writeBytes(ByteArray(256) { index -> (0x80 + (index % 120)).toByte() })
        }
        val dir = root.resolve("outputs").apply { mkdirs() }
        val missing = root.resolve("does-not-exist.bin")

        assertEquals(HostFileInspection.Text(kotlinFile.absolutePath), service.inspect(kotlinFile.absolutePath))
        assertEquals(HostFileInspection.Text(svgFile.absolutePath), service.inspect(svgFile.absolutePath))
        assertEquals(HostFileInspection.Text(emptyFile.absolutePath), service.inspect(emptyFile.absolutePath))
        assertEquals(HostFileInspection.Text(scriptNoExt.absolutePath), service.inspect(scriptNoExt.absolutePath))
        assertEquals(HostFileInspection.Text(boundaryUtf8.absolutePath), service.inspect(boundaryUtf8.absolutePath))

        assertEquals(HostFileInspection.NonText(pngFile.absolutePath), service.inspect(pngFile.absolutePath))
        assertEquals(HostFileInspection.NonText(asciiHeaderPdf.absolutePath), service.inspect(asciiHeaderPdf.absolutePath))
        assertEquals(HostFileInspection.NonText(extensionlessPdf.absolutePath), service.inspect(extensionlessPdf.absolutePath))
        assertEquals(HostFileInspection.NonText(extensionlessBinary.absolutePath), service.inspect(extensionlessBinary.absolutePath))
        assertEquals(HostFileInspection.NonText(invalidUtf8NoNull.absolutePath), service.inspect(invalidUtf8NoNull.absolutePath))

        assertEquals(HostFileInspection.Directory(dir.absolutePath), service.inspect(dir.absolutePath))
        assertEquals(HostFileInspection.Missing, service.inspect(missing.absolutePath))
    }

    @Test
    fun revealInFileManagerInvokesCallbackForExistingPathsAndFailsForMissing() = runBlocking {
        val root = createTempDirectory("andy-host-reveal-root").toFile()
        val artifact = root.resolve("app-debug.apk").apply { writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x00)) }
        val folder = root.resolve("dist").apply { mkdirs() }
        val revealed = mutableListOf<File>()

        val service = DesktopHostFileService(
            indexDir = createTempDirectory("andy-host-reveal-index").toFile(),
            revealFile = { revealed += it },
        )

        val fileResult = service.revealInFileManager(artifact.absolutePath)
        assertTrue(fileResult.isSuccess)
        assertEquals(artifact.absolutePath, fileResult.stdout)

        val dirResult = service.revealInFileManager(folder.absolutePath)
        assertTrue(dirResult.isSuccess)
        assertEquals(listOf(artifact.absolutePath, folder.absolutePath), revealed.map { it.absolutePath })

        val missingResult = service.revealInFileManager(root.resolve("missing.png").absolutePath)
        assertFalse(missingResult.isSuccess)
    }
}
