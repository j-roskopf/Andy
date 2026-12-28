package app.andy.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class KnownHostModelsTest {
    private val sampleHosts = listOf(
        KnownHost(
            token = "garden",
            displayName = "Garden",
            sshTarget = "ada@garden-box",
            address = "100.64.0.10",
            user = "ada",
            os = "linux",
            sources = listOf(KnownHostSource.SavedSsh, KnownHostSource.Tailscale),
        ),
        KnownHost(
            token = "otherHost",
            displayName = "otherHost",
            sshTarget = "otherHost",
            address = "10.0.0.5",
            user = "alice",
            port = 2222,
            sources = listOf(KnownHostSource.SshConfig),
        ),
        KnownHost(
            token = "mac-mini",
            displayName = "mac-mini",
            sshTarget = "mac-mini.tail123.ts.net",
            address = "100.64.0.12",
            os = "macOS",
            sources = listOf(KnownHostSource.Tailscale),
        ),
    )

    @Test
    fun sanitizeKnownHostTokenStripsWhitespaceAndPunctuation() {
        assertEquals("Build-Rack", sanitizeKnownHostToken("  Build Rack  "))
        assertEquals("otherHost", sanitizeKnownHostToken("#otherHost"))
        assertEquals("ada@garden-box", sanitizeKnownHostToken("ada@garden-box"))
        assertEquals("mac-mini", sanitizeKnownHostToken("mac mini!"))
    }

    @Test
    fun findReferencedKnownHostsResolvesCaseInsensitiveAndHandlesPunctuation() {
        val found = findReferencedKnownHosts(
            text = "build X on #otherhost. Also compare with #GARDEN, ignore #123 and foo#mac-mini.",
            knownHosts = sampleHosts,
        )
        assertEquals(listOf("otherHost", "garden"), found.map { it.token })
    }

    @Test
    fun findReferencedKnownHostsDeduplicatesRepeatedMentions() {
        val found = findReferencedKnownHosts(
            text = "sync #otherHost then test #otherHost again",
            knownHosts = sampleHosts,
        )
        assertEquals(listOf("otherHost"), found.map { it.token })
    }

    @Test
    fun filterKnownHostsRanksExactAndPrefixMatchesFirst() {
        val hosts = listOf(
            KnownHost("alpha-host", "Alpha Host", "alpha-host"),
            KnownHost("otherHost", "otherHost", "otherHost"),
            KnownHost("host", "Build Host", "host.internal"),
            KnownHost("buildbox", "other build", "10.0.0.2"),
        )
        assertEquals(
            listOf("host", "alpha-host", "otherHost"),
            filterKnownHosts(hosts, "host").map { it.token },
        )
        assertEquals(hosts, filterKnownHosts(hosts, ""))
    }

    @Test
    fun resolveKnownHostMatchesHashTokenTargetDisplayNameAndAddress() {
        assertEquals("garden", resolveKnownHost("#garden", sampleHosts)?.token)
        assertEquals("garden", resolveKnownHost("GARDEN", sampleHosts)?.token)
        assertEquals("garden", resolveKnownHost("ada@garden-box", sampleHosts)?.token)
        assertEquals("garden", resolveKnownHost("garden-box", sampleHosts)?.token)
        assertEquals("garden", resolveKnownHost("100.64.0.10", sampleHosts)?.token)
        assertEquals("otherHost", resolveKnownHost("#otherhost", sampleHosts)?.token)
        assertEquals(null, resolveKnownHost("#nonexistent", sampleHosts))
    }

    @Test
    fun promptWithHostHintsDirectsAgentToAndyMcpToolsWithTargetDetails() {
        val labeled = sampleHosts[0].copy(displayName = "Garden Box")
        val rendered = promptWithHostHints(
            text = "build X on #otherHost and #garden",
            hosts = listOf(sampleHosts[1], labeled),
        )
        assertTrue(rendered.startsWith("build X on #otherHost and #garden\n\n"))
        assertTrue(rendered.contains("host.projects"))
        assertTrue(rendered.contains("host.mcp_call"))
        assertTrue(rendered.contains("host.exec"))
        assertTrue(rendered.contains("- #otherHost: target=otherHost (host: 10.0.0.5, user: alice, port: 2222)"))
        assertTrue(rendered.contains("- #garden (Garden Box): target=ada@garden-box (host: 100.64.0.10, linux)"))
        assertFalse(rendered.contains("user: ada"), "user already present in ada@garden-box")
    }

    @Test
    fun promptWithHostHintsIsNoOpWhenEmpty() {
        assertEquals("build X", promptWithHostHints("build X", emptyList()))
        assertEquals("build X", promptWithInlineHostHints("build X", emptyList()))
    }

    @Test
    fun taskPromptAndFollowUpInjectHostHints() {
        val host = sampleHosts[1]
        val task = AgentTask(
            id = "t1",
            title = "Build",
            prompt = "build X on #otherHost",
            agent = AgentKind.ClaudeCode,
            hostHints = listOf(host),
            createdAtMillis = 1L,
        )
        val initial = task.promptForCli()
        assertTrue(initial.contains("build X on #otherHost"))
        assertTrue(initial.contains("target=otherHost (host: 10.0.0.5, user: alice, port: 2222)"))
        assertTrue(initial.contains("host.mcp_call"))

        val followUp = task.followUpCliPayload(
            text = "run tests on #otherHost",
            imagePaths = emptyList(),
            hosts = listOf(host),
        )
        assertTrue(followUp.prompt.contains("run tests on #otherHost"))
        assertTrue(followUp.prompt.contains("target=otherHost"))

        val live = task.followUpPromptForLiveTerminal(
            text = "run tests on #otherHost",
            imagePaths = emptyList(),
            hosts = listOf(host),
        )
        assertFalse('\n' in live)
        assertTrue(live.contains("#otherHost (target=otherHost"))
    }
}
