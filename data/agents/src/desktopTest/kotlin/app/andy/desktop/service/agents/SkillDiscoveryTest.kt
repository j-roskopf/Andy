package app.andy.desktop.service.agents

import app.andy.model.AgentKind
import app.andy.model.composerSkillsForSlashMenu
import app.andy.model.isGrillMeSkillName
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SkillDiscoveryTest {
    @Test
    fun codexDiscoversPortableGrillSkillsFromAgentsDirectory() {
        val home = createTempDirectory("andy-skill-home").toFile()
        val agentsSkills = File(home, ".agents/skills").apply { mkdirs() }
        File(agentsSkills, "grill-me/SKILL.md").apply {
            parentFile.mkdirs()
            writeText("---\nname: grill-me\ndescription: sharpen the plan\n---\n")
        }
        File(agentsSkills, "grilling/SKILL.md").apply {
            parentFile.mkdirs()
            writeText("---\nname: grilling\ndescription: interview the user\n---\n")
        }

        val previousHome = System.getProperty("user.home")
        System.setProperty("user.home", home.absolutePath)
        try {
            val discovered = discoverAgentSkills(AgentKind.Codex, directory = null)
            assertTrue(discovered.any { isGrillMeSkillName(it.name) })
        } finally {
            if (previousHome == null) {
                System.clearProperty("user.home")
            } else {
                System.setProperty("user.home", previousHome)
            }
            home.deleteRecursively()
        }
    }

    @Test
    fun openCodeDiscoversClaudeAndAgentsCompatibilityRoots() {
        val home = createTempDirectory("andy-skill-opencode").toFile()
        val workspace = createTempDirectory("andy-skill-opencode-ws").toFile()
        writeSkill(File(home, ".config/opencode/skills"), "opencode-native", "native")
        writeSkill(File(home, ".claude/skills"), "gh-ship-pr", "ship from claude root")
        writeSkill(File(home, ".agents/skills"), "brandkit", "brand kit")
        // A later compatibility root must not override OpenCode's own skill of the same name.
        writeSkill(File(home, ".claude/skills"), "opencode-native", "must lose to native")

        val previousHome = System.getProperty("user.home")
        System.setProperty("user.home", home.absolutePath)
        try {
            val discovered = discoverAgentSkills(AgentKind.OpenCode, directory = workspace.absolutePath)
            assertEquals(listOf("brandkit", "gh-ship-pr", "opencode-native"), discovered.map { it.name })
            assertEquals("ship from claude root", discovered.single { it.name == "gh-ship-pr" }.description)
            assertEquals("native", discovered.single { it.name == "opencode-native" }.description)
        } finally {
            if (previousHome == null) {
                System.clearProperty("user.home")
            } else {
                System.setProperty("user.home", previousHome)
            }
            home.deleteRecursively()
            workspace.deleteRecursively()
        }
    }

    @Test
    fun honorsUserInvocableFalseInFrontmatter() {
        val home = createTempDirectory("andy-skill-invocable").toFile()
        val skillsRoot = File(home, ".codex/skills").apply { mkdirs() }
        File(skillsRoot, "andy-orchestration/SKILL.md").apply {
            parentFile.mkdirs()
            writeText(
                """
                ---
                name: andy-orchestration
                description: reference only
                user-invocable: false
                ---
                # ref
                """.trimIndent(),
            )
        }
        File(skillsRoot, "andy-handoff/SKILL.md").apply {
            parentFile.mkdirs()
            writeText(
                """
                ---
                name: andy-handoff
                description: handoff
                user-invocable: true
                ---
                # handoff
                """.trimIndent(),
            )
        }

        val previousHome = System.getProperty("user.home")
        System.setProperty("user.home", home.absolutePath)
        try {
            val discovered = discoverAgentSkills(AgentKind.Codex, directory = null)
            val orchestration = discovered.single { it.name == "andy-orchestration" }
            val handoff = discovered.single { it.name == "andy-handoff" }
            assertFalse(orchestration.userInvocable)
            assertTrue(handoff.userInvocable)
            assertEquals(
                listOf("andy-handoff"),
                composerSkillsForSlashMenu(discovered, commands = emptyList()).map { it.name },
            )
        } finally {
            if (previousHome == null) {
                System.clearProperty("user.home")
            } else {
                System.setProperty("user.home", previousHome)
            }
            home.deleteRecursively()
        }
    }

    @Test
    fun andySwarmAppearsWhenInstalledIntoProviderRoot() {
        val home = createTempDirectory("andy-skill-swarm").toFile()
        val previousHome = System.getProperty("user.home")
        System.setProperty("user.home", home.absolutePath)
        try {
            OrchestrationSkillInstaller.ensureInstalled(home)
            val discovered = discoverAgentSkills(AgentKind.Codex, directory = null)
            assertTrue(discovered.any { it.name == "andy-swarm" && it.userInvocable })
            val orch = discovered.single { it.name == "andy-orchestration" }
            assertFalse(orch.userInvocable)
            assertTrue(
                File(orch.path).readText().contains("chat.await"),
                "installed andy-orchestration should include chat.await rewrite",
            )
        } finally {
            if (previousHome == null) {
                System.clearProperty("user.home")
            } else {
                System.setProperty("user.home", previousHome)
            }
            home.deleteRecursively()
        }
    }

    @Test
    fun installedGhShipPrParsesFoldedDescription() {
        val home = createTempDirectory("andy-skill-ship-pr").toFile()
        val previousHome = System.getProperty("user.home")
        System.setProperty("user.home", home.absolutePath)
        try {
            OrchestrationSkillInstaller.ensureInstalled(home)
            val discovered = discoverAgentSkills(AgentKind.Codex, directory = null)
            val ship = discovered.single { it.name == "gh-ship-pr" }
            assertTrue(ship.userInvocable)
            assertTrue(
                ship.description.startsWith("End-to-end GitHub pull request shipping and babysitting."),
                "folded description should be unfolded, got: ${ship.description}",
            )
            assertTrue(ship.description.endsWith("unless the user opts out."))
            assertFalse(ship.description.contains(">-"))
            assertTrue(
                composerSkillsForSlashMenu(discovered, commands = emptyList()).any { it.name == "gh-ship-pr" },
            )
        } finally {
            if (previousHome == null) {
                System.clearProperty("user.home")
            } else {
                System.setProperty("user.home", previousHome)
            }
            home.deleteRecursively()
        }
    }

    private fun writeSkill(root: File, name: String, description: String) {
        File(root, "$name/SKILL.md").apply {
            parentFile.mkdirs()
            writeText("---\nname: $name\ndescription: $description\n---\n# $name\n")
        }
    }
}
