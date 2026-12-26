package app.andy.desktop.service.agents

import app.andy.model.AgentKind
import app.andy.model.hasVendorCli
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class OrchestrationSkillInstallerTest {
    @Test
    fun ensureInstalledWritesAllSkillsToAllProviderRoots() {
        val home = File.createTempFile("andy-orch-skills", null).also {
            it.delete()
            it.mkdirs()
        }
        try {
            OrchestrationSkillInstaller.ensureInstalled(home)
            AgentKind.entries.filter { it.hasVendorCli }.forEach { kind ->
                val root = skillRootsFor(kind, workspace = null, home = home, codexHome = File(home, ".codex"))
                    .first()
                OrchestrationSkillInstaller.skills.forEach { (name, content) ->
                    val dest = File(root, "$name/SKILL.md")
                    assertTrue(dest.isFile, "missing $dest for $kind")
                    assertEquals(content, dest.readText())
                }
            }
        } finally {
            home.deleteRecursively()
        }
    }

    @Test
    fun reRunningUnchangedContentDoesNotRewrite() {
        val home = File.createTempFile("andy-orch-skills-mtime", null).also {
            it.delete()
            it.mkdirs()
        }
        try {
            OrchestrationSkillInstaller.ensureInstalled(home)
            val sample = File(
                skillRootsFor(AgentKind.Codex, null, home, File(home, ".codex")).first(),
                "andy-handoff/SKILL.md",
            )
            val mtimeBefore = sample.lastModified()
            Thread.sleep(20)
            OrchestrationSkillInstaller.ensureInstalled(home)
            assertEquals(mtimeBefore, sample.lastModified(), "unchanged content should not rewrite")
        } finally {
            home.deleteRecursively()
        }
    }

    @Test
    fun deletingASkillFileIsRestoredOnNextEnsureInstalled() {
        val home = File.createTempFile("andy-orch-skills-restore", null).also {
            it.delete()
            it.mkdirs()
        }
        try {
            OrchestrationSkillInstaller.ensureInstalled(home)
            val dest = File(
                skillRootsFor(AgentKind.ClaudeCode, null, home, File(home, ".codex")).first(),
                "andy-loop/SKILL.md",
            )
            assertTrue(dest.delete())
            OrchestrationSkillInstaller.ensureInstalled(home)
            assertTrue(dest.isFile)
            assertEquals(OrchestrationSkillInstaller.skills.getValue("andy-loop"), dest.readText())
        } finally {
            home.deleteRecursively()
        }
    }

    @Test
    fun changingInstalledContentIsOverwrittenOnNextEnsureInstalled() {
        val home = File.createTempFile("andy-orch-skills-overwrite", null).also {
            it.delete()
            it.mkdirs()
        }
        try {
            OrchestrationSkillInstaller.ensureInstalled(home)
            val dest = File(
                skillRootsFor(AgentKind.Cursor, null, home, File(home, ".codex")).first(),
                "andy-advisor/SKILL.md",
            )
            dest.writeText("stale local edit\n")
            OrchestrationSkillInstaller.ensureInstalled(home)
            assertEquals(OrchestrationSkillInstaller.skills.getValue("andy-advisor"), dest.readText())
        } finally {
            home.deleteRecursively()
        }
    }

    @Test
    fun ghShipPrShipsWithExecutableShellExamples() {
        val content = OrchestrationSkillInstaller.skills.getValue("gh-ship-pr")
        assertTrue(content.contains("name: gh-ship-pr"))
        assertTrue(content.contains("-F owner=\"\$OWNER\" -F repo=\"\$REPO\" -F number=\"\$PR_NUMBER\""))
        assertTrue(content.contains("query(\$owner:String!,\$repo:String!,\$number:Int!)"))
        assertTrue(content.contains("resolveReviewThread(input:{threadId:\$thread})"))
    }

    @Test
    fun andySwarmInstallsAndOrchestrationHashPropagates() {
        val home = File.createTempFile("andy-orch-swarm", null).also {
            it.delete()
            it.mkdirs()
        }
        try {
            OrchestrationSkillInstaller.ensureInstalled(home)
            assertTrue("andy-swarm" in OrchestrationSkillInstaller.skills)
            val root = skillRootsFor(AgentKind.Codex, null, home, File(home, ".codex")).first()
            val swarm = File(root, "andy-swarm/SKILL.md")
            assertTrue(swarm.isFile)
            assertEquals(OrchestrationSkillInstaller.skills.getValue("andy-swarm"), swarm.readText())
            val orch = File(root, "andy-orchestration/SKILL.md").readText()
            assertTrue(orch.contains("chat.await"), "orchestration should document chat.await")
            assertTrue(orch.contains("notifyParentOnCompletion"), "orchestration should document parent notify")
            swarm.writeText("stale")
            OrchestrationSkillInstaller.ensureInstalled(home)
            assertEquals(OrchestrationSkillInstaller.skills.getValue("andy-swarm"), swarm.readText())
        } finally {
            home.deleteRecursively()
        }
    }
}
