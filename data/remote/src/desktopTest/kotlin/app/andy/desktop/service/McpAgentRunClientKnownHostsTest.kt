package app.andy.desktop.service

import app.andy.desktop.service.remote.SshRemoteProbes
import app.andy.model.KnownHost
import app.andy.model.KnownHostSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

class McpAgentRunClientKnownHostsTest {
    @Test
    fun fallsBackToLocalDiscoveryWhenDaemonCannotServeHostList() = runBlocking {
        val dir = Files.createTempDirectory("mcp-hosts-fallback").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val missingSocket = File(dir, "missing.sock")
            val expected = listOf(
                KnownHost(
                    token = "100.119.0.5",
                    displayName = "joeroskopf@100.119.0.5",
                    sshTarget = "joeroskopf@100.119.0.5",
                    user = "joeroskopf",
                    sources = listOf(KnownHostSource.SavedSsh),
                ),
            )
            val client = McpAgentRunClient(
                scope = scope,
                socketPath = missingSocket,
                fallbackKnownHosts = { expected },
            )
            val loaded = client.loadKnownHosts(forceRefresh = true)
            assertEquals(expected, loaded)
            assertEquals(expected, client.knownHosts.value)
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }

    @Test
    fun parsesRemoteKnownHostProbeOutputAcrossAllThreeSources() {
        val raw = """
            ${SshRemoteProbes.WS_MARKER}
            savedSshTargets=ada@garden-box\nbuildbox
            sshTargetAlias.count=1
            sshTargetAlias.0.k=ada@garden-box
            sshTargetAlias.0.v=Garden
            ${SshRemoteProbes.SSH_MARKER}
            Host otherHost
                HostName 10.0.0.5
                User alice
                Port 2222
            ${SshRemoteProbes.TS_MARKER}
            {"BackendState":"Running","Self":{"ID":"self"},"Peer":{"p1":{"ID":"p1","HostName":"mac-mini","DNSName":"mac-mini.tail.ts.net.","TailscaleIPs":["100.64.0.12"],"OS":"macOS","Online":true}}}
        """.trimIndent()

        val hosts = SshRemoteProbes.parseRemoteKnownHostProbeOutput(raw)
        assertEquals(listOf("Garden", "buildbox", "otherHost", "mac-mini"), hosts.map { it.token })
        val garden = hosts.first { it.token == "Garden" }
        assertEquals("ada@garden-box", garden.sshTarget)
        val other = hosts.first { it.token == "otherHost" }
        assertEquals("10.0.0.5", other.address)
        assertEquals(2222, other.port)
        val mini = hosts.first { it.token == "mac-mini" }
        assertEquals("macOS", mini.os)
    }
}
