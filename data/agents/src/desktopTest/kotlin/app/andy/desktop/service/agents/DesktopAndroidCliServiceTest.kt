package app.andy.desktop.service.agents

import app.andy.service.AndroidCliState
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopAndroidCliServiceTest {

    @Test
    fun detectsInstallTargetForKnownPlatforms() {
        val os = System.getProperty("os.name").lowercase()
        val target = detectAndroidCliInstallTarget()
        when {
            os.contains("mac") || os.contains("darwin") -> {
                assertTrue(target == "darwin_arm64" || target == "darwin_x86_64", "unexpected: $target")
            }
            os.contains("linux") -> {
                assertTrue(target == "linux_x86_64" || target == null, "unexpected: $target")
            }
        }
    }

    @Test
    fun parsesPluginManifestSkillPaths() {
        val json = """
            {
              "name": "android-skills",
              "version": "1.0.29",
              "skills": [
                "./navigation/navigation-3",
                "./build-system/agp/agp-9-upgrade",
                "./system/edge-to-edge"
              ]
            }
        """.trimIndent()

        assertEquals(
            listOf("navigation/navigation-3", "build-system/agp/agp-9-upgrade", "system/edge-to-edge"),
            parseMarketplaceSkillPaths(json),
        )
    }

    @Test
    fun parsesMarketplaceSkillPaths() {
        val json = """
            {
              "name": "android-skills",
              "plugins": [
                {
                  "name": "android-skills",
                  "skills": [
                    "./navigation/navigation-3",
                    "./build-system/agp/agp-9-upgrade",
                    "./system/edge-to-edge"
                  ]
                }
              ]
            }
        """.trimIndent()

        assertEquals(
            listOf("navigation/navigation-3", "build-system/agp/agp-9-upgrade", "system/edge-to-edge"),
            parseMarketplaceSkillPaths(json),
        )
    }

    @Test
    fun marketplaceParsingToleratesMalformedInput() {
        assertEquals(emptyList(), parseMarketplaceSkillPaths("not json"))
        assertEquals(emptyList(), parseMarketplaceSkillPaths("{}"))
        assertEquals(emptyList(), parseMarketplaceSkillPaths("""{"plugins": []}"""))
        assertEquals(emptyList(), parseMarketplaceSkillPaths("""{"skills": "not-an-array"}"""))
    }

    @Test
    fun parsesNameAndFoldedDescription() {
        val markdown = """
            ---
            name: navigation-3
            description: Learn how to install and migrate to Jetpack Navigation 3, and how to
              implement features and patterns such as deep links and multiple backstacks.
            license: Complete terms in LICENSE.txt
            metadata:
              author: Google LLC
            ---
            # Navigation 3
        """.trimIndent()

        val (name, description) = parseSkillFrontmatter(markdown)
        assertEquals("navigation-3", name)
        assertEquals(
            "Learn how to install and migrate to Jetpack Navigation 3, and how to " +
                "implement features and patterns such as deep links and multiple backstacks.",
            description,
        )
    }

    @Test
    fun parsesSingleLineDescription() {
        val markdown = """
            ---
            name: r8-analyzer
            description: Analyzes Android build files and R8 keep rules.
            ---
            body
        """.trimIndent()

        val (name, description) = parseSkillFrontmatter(markdown)
        assertEquals("r8-analyzer", name)
        assertEquals("Analyzes Android build files and R8 keep rules.", description)
    }

    @Test
    fun missingFrontmatterYieldsNulls() {
        assertNull(parseSkillFrontmatter("# Heading\nNo frontmatter").first)
        assertNull(parseSkillFrontmatter(null).second)
        assertNull(parseSkillFrontmatter("").second)
    }

    @Test
    fun refreshLoadsPluginCatalogAndCountsInstalledSkills(): Unit = runBlocking {
        val tempHome = Files.createTempDirectory("andy-android-cli-test-").toFile()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        try {
            val installedSkillDir = File(tempHome, ".gemini/antigravity-cli/skills/navigation-3").apply { mkdirs() }
            File(installedSkillDir, "SKILL.md").writeText("---\nname: navigation-3\n---\n")

            server.createContext("/.claude-plugin/plugin.json") { exchange ->
                val body = """
                    {
                      "name": "android-skills",
                      "skills": [
                        "./navigation/navigation-3",
                        "./performance/r8-analyzer"
                      ]
                    }
                """.trimIndent().toByteArray()
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            }
            server.createContext("/navigation/navigation-3/SKILL.md") { exchange ->
                val body = """
                    ---
                    name: navigation-3
                    description: Navigation 3 guide.
                    ---
                """.trimIndent().toByteArray()
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            }
            server.createContext("/performance/r8-analyzer/SKILL.md") { exchange ->
                val body = """
                    ---
                    name: r8-analyzer
                    description: R8 keep rule analysis.
                    ---
                """.trimIndent().toByteArray()
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            }
            server.start()

            val base = "http://127.0.0.1:${server.address.port}"
            val service = DesktopAndroidCliService(
                home = tempHome,
                installTarget = "darwin_arm64",
                catalogUrl = "$base/.claude-plugin/plugin.json",
                rawSkillsBase = base,
            )

            service.refresh()

            val ready = service.state.value as? AndroidCliState.Ready
            assertNotNull(ready)
            assertNull(ready.snapshot.catalogError)
            assertEquals(listOf("navigation-3", "r8-analyzer"), ready.snapshot.availableSkills.map { it.name })
            assertEquals(setOf("navigation-3"), ready.snapshot.installedSkills)
        } finally {
            server.stop(0)
            tempHome.deleteRecursively()
        }
    }

    @Test
    fun refreshReportsErrorWhenCatalogHasNoSkills(): Unit = runBlocking {
        val tempHome = Files.createTempDirectory("andy-android-cli-empty-").toFile()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        try {
            server.createContext("/.claude-plugin/marketplace.json") { exchange ->
                val body = """{"name": "android-skills", "plugins": [{"name": "android-skills", "source": "./"}]}"""
                    .toByteArray()
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            }
            server.start()

            val base = "http://127.0.0.1:${server.address.port}"
            val service = DesktopAndroidCliService(
                home = tempHome,
                installTarget = "darwin_arm64",
                catalogUrl = "$base/.claude-plugin/marketplace.json",
                rawSkillsBase = base,
            )

            service.refresh()

            val ready = service.state.value as? AndroidCliState.Ready
            assertNotNull(ready)
            assertTrue(ready.snapshot.availableSkills.isEmpty())
            assertNotNull(ready.snapshot.catalogError)
        } finally {
            server.stop(0)
            tempHome.deleteRecursively()
        }
    }
}
