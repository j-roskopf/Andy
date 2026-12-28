package app.andy.desktop.service.agents

import app.andy.model.KnownHostSource
import app.andy.model.WorkspaceState
import app.andy.service.WorkspaceStore
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Assume.assumeFalse

class KnownHostDiscoveryTest {
    @Test
    fun parseSavedSshHostsUsesAliasWhenPresentAndParsesUser() {
        val hosts = parseSavedSshHosts(
            savedTargets = listOf("ada@garden-box", "buildbox"),
            targetAliases = mapOf("ada@garden-box" to "Garden"),
        )
        assertEquals(2, hosts.size)
        assertEquals("Garden", hosts[0].token)
        assertEquals("Garden", hosts[0].displayName)
        assertEquals("ada@garden-box", hosts[0].sshTarget)
        assertEquals("ada", hosts[0].user)
        assertEquals(listOf(KnownHostSource.SavedSsh), hosts[0].sources)

        assertEquals("buildbox", hosts[1].token)
        assertEquals("buildbox", hosts[1].sshTarget)
    }

    @Test
    fun parseSshConfigHandlesHostsIncludesWildcardsMatchAndFirstMatchWins() {
        val tempDir = Files.createTempDirectory("ssh-config-test").toFile()
        try {
            val confD = File(tempDir, "config.d").also { it.mkdirs() }
            File(confD, "extra.conf").writeText(
                """
                # Included host
                Host gpu-node
                    HostName=10.0.0.42
                    User ml
                    Port 2200
                """.trimIndent(),
            )
            val mainConfig = File(tempDir, "config")
            mainConfig.writeText(
                """
                Include config.d/*.conf

                Host *
                    User default-user

                Host otherHost aliasTwo *.ignored !negated
                    HostName 10.0.0.5
                    User alice
                    Port 2222

                Host otherHost
                    User should-not-override

                Match host something
                    HostName 192.168.99.99
                """.trimIndent(),
            )

            val parsed = readSshConfigFile(mainConfig)
            assertEquals(listOf("gpu-node", "otherHost", "aliasTwo"), parsed.map { it.token })

            val gpu = parsed.first { it.token == "gpu-node" }
            assertEquals("10.0.0.42", gpu.address)
            assertEquals("ml", gpu.user)
            assertEquals(2200, gpu.port)

            val other = parsed.first { it.token == "otherHost" }
            assertEquals("10.0.0.5", other.address)
            assertEquals("alice", other.user)
            assertEquals(2222, other.port)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun parseTailscaleStatusJsonKeepsOnlyOnlineNonSelfNonMullvadPeers() {
        val raw = """
            {
              "BackendState": "Running",
              "Self": { "ID": "self-1", "HostName": "my-mac" },
              "Peer": {
                "k1": {
                  "ID": "self-1",
                  "HostName": "my-mac",
                  "DNSName": "my-mac.tail123.ts.net.",
                  "TailscaleIPs": ["100.64.0.1"],
                  "OS": "macOS",
                  "Online": true
                },
                "k2": {
                  "ID": "peer-1",
                  "HostName": "build-linux",
                  "DNSName": "build-linux.tail123.ts.net.",
                  "TailscaleIPs": ["fd7a:115c::2", "100.64.0.2"],
                  "OS": "linux",
                  "Online": true
                },
                "k3": {
                  "ID": "peer-offline",
                  "HostName": "sleeping-box",
                  "DNSName": "sleeping-box.tail123.ts.net.",
                  "TailscaleIPs": ["100.64.0.3"],
                  "OS": "linux",
                  "Online": false
                },
                "k4": {
                  "ID": "mullvad-1",
                  "HostName": "us-nyc-wg-001",
                  "DNSName": "us-nyc-wg-001.mullvad.ts.net.",
                  "TailscaleIPs": ["100.64.0.99"],
                  "OS": "linux",
                  "Online": true
                }
              }
            }
        """.trimIndent()

        val peers = parseTailscaleStatusJson(raw)
        assertEquals(1, peers.size)
        val linux = peers.single()
        assertEquals("build-linux", linux.token)
        assertEquals("build-linux.tail123.ts.net", linux.sshTarget)
        assertEquals("100.64.0.2", linux.address)
        assertEquals("linux", linux.os)
        assertEquals(listOf(KnownHostSource.Tailscale), linux.sources)

        assertTrue(parseTailscaleStatusJson("""{"BackendState":"Stopped","Peer":{}}""").isEmpty())
    }

    @Test
    fun mergeKnownHostsDeduplicatesAndEnrichesAcrossSources() {
        val saved = parseSavedSshHosts(
            savedTargets = listOf("ada@garden-box", "root@garden-box"),
            targetAliases = mapOf("ada@garden-box" to "Garden"),
        )
        val ssh = parseSshConfig(
            """
            Host garden-box
                HostName 100.64.0.10
                Port 2222

            Host buildbox
                HostName 10.0.0.8
                User ci
            """.trimIndent(),
        )
        val ts = parseTailscaleStatusJson(
            """
            {
              "BackendState": "Running",
              "Self": { "ID": "self" },
              "Peer": {
                "p1": {
                  "ID": "p1",
                  "HostName": "garden-box",
                  "DNSName": "garden-box.tail.ts.net.",
                  "TailscaleIPs": ["100.64.0.10"],
                  "OS": "linux",
                  "Online": true
                },
                "p2": {
                  "ID": "p2",
                  "HostName": "mac-mini",
                  "DNSName": "mac-mini.tail.ts.net.",
                  "TailscaleIPs": ["100.64.0.12"],
                  "OS": "macOS",
                  "Online": true
                }
              }
            }
            """.trimIndent(),
        )

        val merged = mergeKnownHosts(saved, ssh, ts)
        assertEquals(listOf("Garden", "garden-box", "buildbox", "mac-mini"), merged.map { it.token })

        val garden = merged.first { it.token == "Garden" }
        assertEquals("ada@garden-box", garden.sshTarget)
        assertEquals("100.64.0.10", garden.address)
        assertEquals(2222, garden.port)
        assertEquals("linux", garden.os)
        assertEquals(
            listOf(KnownHostSource.SavedSsh, KnownHostSource.SshConfig, KnownHostSource.Tailscale),
            garden.sources,
        )
    }

    @Test
    fun discoveryCachesTailscaleUntilForceRefresh() = runBlocking {
        val tempDir = Files.createTempDirectory("host-discovery-test").toFile()
        try {
            val sshConfig = File(tempDir, "config").apply {
                writeText("Host otherHost\n  HostName 10.0.0.5\n")
            }
            val fakeWorkspace = object : WorkspaceStore {
                override suspend fun load() = WorkspaceState(savedSshTargets = listOf("ada@box"))
                override suspend fun save(state: WorkspaceState) = Unit
            }
            var tailscaleCalls = 0
            var now = 1_000L
            val discovery = KnownHostDiscovery(
                workspaceStore = fakeWorkspace,
                sshConfigFile = sshConfig,
                tailscaleStatusReader = {
                    tailscaleCalls++
                    """{"BackendState":"Running","Self":{"ID":"self"},"Peer":{"p1":{"ID":"p1","HostName":"peer-$tailscaleCalls","DNSName":"peer-$tailscaleCalls.ts.net.","TailscaleIPs":["100.64.0.$tailscaleCalls"],"Online":true}}}"""
                },
                tailscaleCacheTtlMs = 15_000L,
                clockMillis = { now },
            )

            val first = discovery.discover()
            assertEquals(1, tailscaleCalls)
            assertEquals(listOf("box", "otherHost", "peer-1"), first.map { it.token })

            now += 5_000L
            val cached = discovery.discover()
            assertEquals(1, tailscaleCalls)
            assertEquals(listOf("box", "otherHost", "peer-1"), cached.map { it.token })

            val forced = discovery.discover(forceRefresh = true)
            assertEquals(2, tailscaleCalls)
            assertEquals(listOf("box", "otherHost", "peer-2"), forced.map { it.token })
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun readProcessStdoutBoundedReturnsNullWhenChildKeepsStdoutOpen() {
        assumeFalse(System.getProperty("os.name").contains("win", ignoreCase = true))
        val process = ProcessBuilder("/bin/sh", "-c", "printf 'partial'; sleep 30")
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start()
        val started = System.currentTimeMillis()
        val output = readProcessStdoutBounded(process, timeoutSeconds = 1)
        val elapsed = System.currentTimeMillis() - started
        assertNull(output)
        assertTrue(elapsed < 5_000, "expected bounded read to finish under 5s, took ${elapsed}ms")
    }

    @Test
    fun readProcessStdoutBoundedReturnsStdoutOnCleanExit() {
        assumeFalse(System.getProperty("os.name").contains("win", ignoreCase = true))
        val process = ProcessBuilder("/bin/sh", "-c", "printf '{\"ok\":true}'")
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start()
        assertEquals("""{"ok":true}""", readProcessStdoutBounded(process, timeoutSeconds = 5))
    }
    @Test
    fun findTailscaleBinaryFindsWindowsExeOnPath() {
        val dir = Files.createTempDirectory("tailscale-path-test").toFile()
        try {
            val exe = File(dir, "tailscale.exe").apply {
                writeText("stub")
                setExecutable(true)
            }
            val found = findTailscaleBinary(
                isWindows = true,
                pathEnv = dir.absolutePath,
                programFiles = null,
            )
            assertEquals(exe.absolutePath, found)
        } finally {
            dir.deleteRecursively()
        }
    }
}
